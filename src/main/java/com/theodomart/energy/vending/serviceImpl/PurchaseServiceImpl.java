package com.theodomart.energy.vending.serviceImpl;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.common.error.IdempotencyConflictException;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.common.tx.AfterCommit;
import com.theodomart.energy.ledger.service.AccountRef;
import com.theodomart.energy.ledger.service.EntryType;
import com.theodomart.energy.ledger.service.JournalEntryCommand;
import com.theodomart.energy.ledger.service.JournalEntryView;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.ledger.service.PostingLine;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.property.service.ActiveTenancy;
import com.theodomart.energy.property.service.BuildingOwnerLookup;
import com.theodomart.energy.property.service.TenancyService;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.tariff.service.ActivePricing;
import com.theodomart.energy.tariff.service.PriceBreakdown;
import com.theodomart.energy.tariff.service.PricingCalculator;
import com.theodomart.energy.tariff.service.TariffService;
import com.theodomart.energy.vending.domain.EnergyPurchase;
import com.theodomart.energy.vending.domain.PurchaseStatus;
import com.theodomart.energy.vending.event.EnergyPurchased;
import com.theodomart.energy.vending.repository.EnergyPurchaseRepository;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import com.theodomart.energy.vending.service.MeterNotOperationalException;
import com.theodomart.energy.vending.service.PurchaseService;
import com.theodomart.energy.vending.service.PurchaseView;
import com.theodomart.energy.vending.service.QuoteView;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PurchaseServiceImpl implements PurchaseService {

	static final String VENDS_COUNTER = "meterpay.vends.total";

	static final String REFERENCE_TYPE = "ENERGY_PURCHASE";

	/** The id last, so purchases made in the same microsecond keep their order across pages. */
	private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

	private static final long WH_PER_KWH = 1_000;

	/** DESIGN 8.2 and 7.2: a suspended meter can only return to where it was, and a decommissioned one nowhere. */
	private static final Set<String> NOT_OPERATIONAL = Set.of("SUSPENDED", "DECOMMISSIONED");

	private static final Logger log = LoggerFactory.getLogger(PurchaseServiceImpl.class);

	private final EnergyPurchaseRepository purchases;

	private final MeterService meters;

	private final TenancyService tenancies;

	private final BuildingOwnerLookup buildings;

	private final TariffService tariffs;

	private final PricingCalculator calculator;

	private final LedgerService ledger;

	private final MeterCreditService credits;

	private final OutboxWriter outbox;

	private final TransactionTemplate transactions;

	private final TransactionTemplate readOnly;

	private final AuditService audit;

	private final Clock clock;

	private final Counter vends;

	public PurchaseServiceImpl(EnergyPurchaseRepository purchases, MeterService meters, TenancyService tenancies,
			BuildingOwnerLookup buildings, TariffService tariffs, PricingCalculator calculator, LedgerService ledger,
			MeterCreditService credits, OutboxWriter outbox, AuditService audit,
			PlatformTransactionManager transactionManager, Clock clock, MeterRegistry metrics) {
		this.audit = audit;
		this.purchases = purchases;
		this.meters = meters;
		this.tenancies = tenancies;
		this.buildings = buildings;
		this.tariffs = tariffs;
		this.calculator = calculator;
		this.ledger = ledger;
		this.credits = credits;
		this.outbox = outbox;
		this.transactions = new TransactionTemplate(transactionManager);
		this.readOnly = new TransactionTemplate(transactionManager);
		this.readOnly.setReadOnly(true);
		this.clock = clock;
		this.vends = Counter.builder(VENDS_COUNTER)
			.description("Energy purchases made, not counting replayed requests")
			.register(metrics);
	}

	@Override
	public PurchaseResult purchase(UUID tenantId, UUID meterId, String clientKey, Money amount) {
		String key;
		try {
			key = EnergyPurchase.idempotencyKeyFor(tenantId, clientKey);
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidRequestException(ex.getMessage() + ".");
		}
		return transactions.execute(status -> purchaseInTransaction(tenantId, meterId, key, amount, status));
	}

	private PurchaseResult purchaseInTransaction(UUID tenantId, UUID meterId, String key, Money amount,
			TransactionStatus status) {
		// 1. Lock the meter first, always. Purchases of one meter then queue here rather than failing each other's
		// version check, and every purchase takes its locks in one order (meter, then ledger accounts by id), so two
		// purchases cannot deadlock.
		MeterView meter = meters.lockForPurchase(meterId);
		UUID buildingId = buildingOfOccupiedUnit(tenantId, meter);

		// 2. A retry of a purchase already made gets its receipt, whatever has changed since: the price, the meter's
		// state or the wallet. Only a fast path: the insert in step 5 is what decides.
		Optional<EnergyPurchase> earlier = purchases.findByIdempotencyKey(key);
		if (earlier.isPresent()) {
			return new PurchaseResult(replay(earlier.get(), meterId, amount), false);
		}

		// 3. Rules for a new purchase.
		ActivePricing pricing = pricingFor(meter, buildingId);
		PriceBreakdown price = calculator.price(amount, pricing);
		if (!price.energy().isPositive()) {
			throw new InvalidRequestException(amount.format() + " buys no energy at this building's price.");
		}

		// 4. Move the money. A short wallet stops everything here with 422, before anything else is written.
		UUID purchaseId = UUID.randomUUID();
		Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
		UUID landlordId = buildings.landlordOf(buildingId)
			.orElseThrow(() -> new IllegalStateException("Building " + buildingId + " has no landlord"));
		JournalEntryView entry = ledger.post(journalEntry(purchaseId, tenantId, landlordId, price));

		// 5. Claim the key. Losing here means a request with the same key for another meter committed while this one
		// ran; same-meter retries cannot get here, because they queue on the meter lock and step 2 catches them.
		int inserted = purchases.insertIfAbsent(purchaseId, tenantId, meterId, amount.kobo(),
				pricing.vatBasisPoints(), price.vat().kobo(), price.fee().kobo(), price.net().kobo(),
				price.energy().wh(), pricing.version().id(), entry.id(), key,
				PurchaseStatus.CREDIT_PUSH_PENDING.name(), now);
		if (inserted == 0) {
			// Undo step 4 whatever replay decides: the first request's money movement is the only one.
			status.setRollbackOnly();
			EnergyPurchase winner = purchases.findByIdempotencyKey(key)
				.orElseThrow(() -> new IllegalStateException("Purchase key was taken but no purchase has it"));
			return new PurchaseResult(replay(winner, meterId, amount), false);
		}

		// 6. Credit the meter, restore it if it was cut off, and tell the rest of the system.
		credits.apply(new CreditChangeCommand(meterId, CreditEntryType.PURCHASE, price.energy(), purchaseId));
		boolean wasCutOff = meters.restoreAfterPurchase(meterId, price.energy());
		outbox.write(new EnergyPurchased(purchaseId, tenantId, meterId, amount.kobo(), price.energy().wh(),
				wasCutOff, now));
		// Last: every purchase waits for the audit lock here, so it is held only while this transaction commits.
		audit.record(new AuditRecord(tenantId, "ENERGY_PURCHASED", "PURCHASE", purchaseId,
				Map.of("meterId", meterId, "amountKobo", amount.kobo(), "energyWh", price.energy().wh(),
						"tariffVersionId", pricing.version().id(), "journalEntryId", entry.id())));

		AfterCommit.run(vends::increment);
		log.info("Energy purchased: purchaseId={} meterId={} amountKobo={} energyWh={} journalEntryId={}", purchaseId,
				meterId, amount.kobo(), price.energy().wh(), entry.id());
		return new PurchaseResult(new PurchaseView(purchaseId, meterId, PurchaseStatus.CREDIT_PUSH_PENDING.name(),
				amount.kobo(), pricing.vatBasisPoints(), price.vat().kobo(), price.fee().kobo(), price.net().kobo(),
				price.energy().wh(), pricing.version().id(), now), true);
	}

	@Override
	public QuoteView quote(UUID tenantId, UUID meterId, Money amount) {
		return readOnly.execute(status -> {
			// No lock: a quote changes nothing, and the price it shows may change before the tenant buys anyway.
			MeterView meter = meters.get(new CurrentUser(tenantId, Role.TENANT), meterId);
			ActivePricing pricing = pricingFor(meter, buildingOfOccupiedUnit(tenantId, meter));
			PriceBreakdown price = calculator.price(amount, pricing);
			return new QuoteView(meterId, amount.kobo(), pricing.vatBasisPoints(), price.vat().kobo(),
					price.fee().kobo(), price.net().kobo(), price.energy().wh(), pricing.version().rateKoboPerKwh(),
					allInKoboPerKwh(amount, price.energy()), pricing.version().id());
		});
	}

	@Override
	public Page<PurchaseView> history(CurrentUser user, UUID meterId, int page, int size) {
		return readOnly.execute(status -> {
			meters.get(user, meterId);
			List<UUID> onUnit = meters.meterHistory(meterId);
			PageRequest newestFirst = PageRequest.of(page, size, NEWEST_FIRST);
			Page<EnergyPurchase> found = user.role() == Role.TENANT
					? purchases.findByTenantIdAndMeterIdIn(user.id(), onUnit, newestFirst)
					: purchases.findByMeterIdIn(onUnit, newestFirst);
			return found.map(PurchaseServiceImpl::toView);
		});
	}

	/**
	 * What the tenant really pays per kWh, VAT and fee included. Display only, never used to charge, so it is rounded
	 * half up like VAT (ADR-0010) rather than in anyone's favour. Null when the amount buys no energy: there is no price
	 * per kWh of nothing.
	 */
	static Long allInKoboPerKwh(Money amount, Energy energy) {
		if (!energy.isPositive()) {
			return null;
		}
		long doubled = Math.multiplyExact(Math.multiplyExact(amount.kobo(), WH_PER_KWH), 2L);
		return Math.addExact(doubled, energy.wh()) / (2 * energy.wh());
	}

	/** The checks a purchase makes before pricing, shared with quotes so a quote never shows what cannot be bought. */
	private ActivePricing pricingFor(MeterView meter, UUID buildingId) {
		if (NOT_OPERATIONAL.contains(meter.status())) {
			throw new MeterNotOperationalException("This meter is " + meter.status().toLowerCase()
					+ " and cannot be credited.");
		}
		return tariffs.findActivePricing(buildingId)
			.orElseThrow(() -> new MeterNotOperationalException("This meter's building has no price set yet."));
	}

	/**
	 * Only the current tenant of the meter's unit may buy for it. Anyone else, a former tenant included, is told the
	 * meter does not exist (DESIGN 10).
	 */
	private UUID buildingOfOccupiedUnit(UUID tenantId, MeterView meter) {
		return Optional.ofNullable(meter.unitId())
			.flatMap(unitId -> tenancies.findActiveTenancies(tenantId)
				.stream()
				.filter(tenancy -> tenancy.unitId().equals(unitId))
				.findFirst())
			.map(ActiveTenancy::buildingId)
			.orElseThrow(() -> new ResourceNotFoundException("Meter " + meter.id() + " was not found."));
	}

	/** Only a repeat if it is the same purchase; anything else would hide a different request behind the first. */
	private PurchaseView replay(EnergyPurchase existing, UUID meterId, Money amount) {
		if (!existing.getMeterId().equals(meterId) || existing.getAmountKobo() != amount.kobo()) {
			log.warn("Purchase key reused for a different purchase: purchaseId={}", existing.getId());
			throw new IdempotencyConflictException();
		}
		log.info("Purchase request replayed: purchaseId={} status={}", existing.getId(), existing.getStatus());
		return toView(existing);
	}

	/**
	 * DESIGN 6.4. VAT or the fee can round to nothing on a small amount, and a posting must move more than zero, so
	 * such a line is left out rather than posted as zero. The entry still balances: the parts always add up to gross.
	 */
	static JournalEntryCommand journalEntry(UUID purchaseId, UUID tenantId, UUID landlordId, PriceBreakdown price) {
		List<PostingLine> lines = new ArrayList<>(4);
		lines.add(PostingLine.debit(AccountRef.tenantWallet(tenantId), price.gross()));
		if (!price.vat().isZero()) {
			lines.add(PostingLine.credit(AccountRef.vatPayable(), price.vat()));
		}
		if (!price.fee().isZero()) {
			lines.add(PostingLine.credit(AccountRef.platformFeeRevenue(), price.fee()));
		}
		lines.add(PostingLine.credit(AccountRef.landlordRevenue(landlordId), price.net()));
		return new JournalEntryCommand(EntryType.ENERGY_PURCHASE, "purchase:" + purchaseId, REFERENCE_TYPE,
				purchaseId, "Energy purchase", lines);
	}

	static PurchaseView toView(EnergyPurchase p) {
		return new PurchaseView(p.getId(), p.getMeterId(), p.getStatus().name(), p.getAmountKobo(),
				p.getVatBasisPoints(), p.getVatKobo(), p.getFeeKobo(), p.getNetKobo(), p.getEnergyWh(),
				p.getTariffVersionId(), p.getCreatedAt());
	}

}
