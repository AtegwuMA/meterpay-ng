package com.theodomart.energy.vending.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.common.error.IdempotencyConflictException;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.ledger.service.AccountRef;
import com.theodomart.energy.ledger.service.EntryType;
import com.theodomart.energy.ledger.service.InsufficientWalletBalanceException;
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
import com.theodomart.energy.tariff.service.TariffVersionView;
import com.theodomart.energy.vending.domain.EnergyPurchase;
import com.theodomart.energy.vending.domain.PurchaseStatus;
import com.theodomart.energy.vending.event.EnergyPurchased;
import com.theodomart.energy.vending.repository.EnergyPurchaseRepository;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import com.theodomart.energy.vending.service.MeterNotOperationalException;
import com.theodomart.energy.vending.service.PurchaseService.PurchaseResult;
import com.theodomart.energy.vending.service.QuoteView;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.Page;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PurchaseServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-03T10:00:00.123456789Z");

	private static final Money AMOUNT = Money.ofNaira(2_000);

	/** The worked example of DESIGN 6.4. */
	private static final PriceBreakdown PRICE = new PriceBreakdown(AMOUNT, Money.ofKobo(13_953), Money.ofKobo(3_720),
			Money.ofKobo(182_327), Energy.ofWh(8_103));

	private final EnergyPurchaseRepository purchases = mock();

	private final MeterService meters = mock();

	private final TenancyService tenancies = mock();

	private final BuildingOwnerLookup buildings = mock();

	private final TariffService tariffs = mock();

	private final PricingCalculator calculator = mock();

	private final LedgerService ledger = mock();

	private final MeterCreditService credits = mock();

	private final OutboxWriter outbox = mock();

	private final PlatformTransactionManager transactionManager = mock();

	private final SimpleTransactionStatus transaction = new SimpleTransactionStatus();

	private final AuditService audit = mock();

	private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

	private final PurchaseServiceImpl service = new PurchaseServiceImpl(purchases, meters, tenancies, buildings,
			tariffs, calculator, ledger, credits, outbox, audit, transactionManager, Clock.fixed(NOW, ZoneOffset.UTC),
			metrics);

	private final UUID tenant = UUID.randomUUID();

	private final UUID landlord = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	private final UUID unit = UUID.randomUUID();

	private final UUID building = UUID.randomUUID();

	private final UUID tariffVersion = UUID.randomUUID();

	private final UUID journalEntry = UUID.randomUUID();

	private final ActivePricing pricing = new ActivePricing(new TariffVersionView(tariffVersion, building, "Standard",
			22_500, 200, NOW.minusSeconds(86_400), true, NOW.minusSeconds(86_400), null), 750);

	@BeforeEach
	void anOccupiedPricedMeter() {
		when(transactionManager.getTransaction(any())).thenReturn(transaction);
		meterIs("ACTIVE");
		when(tenancies.findActiveTenancies(tenant)).thenReturn(List
			.of(new ActiveTenancy(UUID.randomUUID(), building, "Sunrise Court", unit, "Flat 1", LocalDate.now())));
		when(purchases.findByIdempotencyKey(anyString())).thenReturn(Optional.empty());
		when(tariffs.findActivePricing(building)).thenReturn(Optional.of(pricing));
		when(calculator.price(AMOUNT, pricing)).thenReturn(PRICE);
		when(buildings.landlordOf(building)).thenReturn(Optional.of(landlord));
		when(ledger.post(any())).thenReturn(new JournalEntryView(journalEntry, EntryType.ENERGY_PURCHASE, "k", "x",
				UUID.randomUUID(), NOW));
		when(purchases.insertIfAbsent(any(), any(), any(), anyLong(), anyInt(), anyLong(), anyLong(), anyLong(),
				anyLong(), any(), any(), anyString(), anyString(), any()))
			.thenReturn(1);
	}

	@Test
	void aPurchaseMovesTheMoneyRecordsItCreditsTheMeterAndAnnouncesIt() {
		PurchaseResult result = service.purchase(tenant, meter, "key-1", AMOUNT);

		assertThat(result.created()).isTrue();
		assertThat(result.purchase().amountKobo()).isEqualTo(200_000);
		assertThat(result.purchase().vatKobo()).isEqualTo(13_953);
		assertThat(result.purchase().feeKobo()).isEqualTo(3_720);
		assertThat(result.purchase().netKobo()).isEqualTo(182_327);
		assertThat(result.purchase().energyWh()).isEqualTo(8_103);
		assertThat(result.purchase().vatBasisPoints()).isEqualTo(750);
		assertThat(result.purchase().tariffVersionId()).isEqualTo(tariffVersion);
		assertThat(result.purchase().status()).isEqualTo("CREDIT_PUSH_PENDING");
		assertThat(result.purchase().createdAt()).isEqualTo(Instant.parse("2026-12-03T10:00:00.123456Z"));
		UUID purchaseId = result.purchase().id();

		// The meter is locked before anything is read, and the money moves before the key is claimed.
		InOrder order = inOrder(meters, ledger, purchases, credits, outbox);
		order.verify(meters).lockForPurchase(meter);
		order.verify(ledger).post(any());
		order.verify(purchases)
			.insertIfAbsent(purchaseId, tenant, meter, 200_000, 750, 13_953, 3_720, 182_327, 8_103, tariffVersion,
					journalEntry, EnergyPurchase.idempotencyKeyFor(tenant, "key-1"), "CREDIT_PUSH_PENDING",
					result.purchase().createdAt());
		order.verify(credits)
			.apply(new CreditChangeCommand(meter, CreditEntryType.PURCHASE, Energy.ofWh(8_103), purchaseId));
		order.verify(meters).restoreAfterPurchase(meter, Energy.ofWh(8_103));
		order.verify(outbox)
			.write(new EnergyPurchased(purchaseId, tenant, meter, 200_000, 8_103, false, result.purchase().createdAt()));
		assertThat(transaction.isRollbackOnly()).isFalse();
		assertThat(vends()).isEqualTo(1);
	}

	private double vends() {
		return metrics.get(PurchaseServiceImpl.VENDS_COUNTER).counter().count();
	}

	@Test
	void theJournalEntryFollowsTheRecipeAndPointsAtThePurchase() {
		UUID purchaseId = UUID.randomUUID();

		JournalEntryCommand entry = PurchaseServiceImpl.journalEntry(purchaseId, tenant, landlord, PRICE);

		assertThat(entry.type()).isEqualTo(EntryType.ENERGY_PURCHASE);
		assertThat(entry.referenceType()).isEqualTo("ENERGY_PURCHASE");
		assertThat(entry.referenceId()).isEqualTo(purchaseId);
		assertThat(entry.idempotencyKey()).isEqualTo("purchase:" + purchaseId);
		assertThat(entry.lines()).containsExactly(PostingLine.debit(AccountRef.tenantWallet(tenant), AMOUNT),
				PostingLine.credit(AccountRef.vatPayable(), Money.ofKobo(13_953)),
				PostingLine.credit(AccountRef.platformFeeRevenue(), Money.ofKobo(3_720)),
				PostingLine.credit(AccountRef.landlordRevenue(landlord), Money.ofKobo(182_327)));
	}

	@Test
	void vatAndFeeThatRoundToNothingAreLeftOutOfTheEntry() {
		PriceBreakdown tiny = new PriceBreakdown(Money.ofKobo(30), Money.ZERO, Money.ZERO, Money.ofKobo(30),
				Energy.ofWh(1));

		JournalEntryCommand entry = PurchaseServiceImpl.journalEntry(UUID.randomUUID(), tenant, landlord, tiny);

		assertThat(entry.lines()).containsExactly(PostingLine.debit(AccountRef.tenantWallet(tenant), Money.ofKobo(30)),
				PostingLine.credit(AccountRef.landlordRevenue(landlord), Money.ofKobo(30)));
	}

	@Test
	void aCutOffMeterIsReportedSoItsRelayCanBeClosed() {
		when(meters.restoreAfterPurchase(eq(meter), any())).thenReturn(true);

		service.purchase(tenant, meter, "key-1", AMOUNT);

		ArgumentCaptor<EnergyPurchased> event = ArgumentCaptor.forClass(EnergyPurchased.class);
		verify(outbox).write(event.capture());
		assertThat(event.getValue().meterWasCutOff()).isTrue();
	}

	@Test
	void theSameKeyAgainReturnsTheFirstPurchaseAndChangesNothing() {
		EnergyPurchase first = recorded(meter, 200_000);
		when(purchases.findByIdempotencyKey(EnergyPurchase.idempotencyKeyFor(tenant, "key-1")))
			.thenReturn(Optional.of(first));
		meterIs("SUSPENDED");

		PurchaseResult again = service.purchase(tenant, meter, "key-1", AMOUNT);

		assertThat(again.created()).isFalse();
		assertThat(again.purchase().id()).isEqualTo(first.getId());
		assertThat(again.purchase().energyWh()).isEqualTo(8_103);
		verifyNoInteractions(ledger, credits, outbox, calculator);
		assertThat(vends()).isZero();
	}

	@Test
	void theSameKeyForAnotherAmountIsRefused() {
		EnergyPurchase first = recorded(meter, 100_000);
		when(purchases.findByIdempotencyKey(anyString())).thenReturn(Optional.of(first));

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(IdempotencyConflictException.class);
		verifyNoInteractions(ledger, credits, outbox);
	}

	@Test
	void theSameKeyForAnotherMeterIsRefused() {
		EnergyPurchase other = recorded(UUID.randomUUID(), 200_000);
		when(purchases.findByIdempotencyKey(anyString())).thenReturn(Optional.of(other));

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(IdempotencyConflictException.class);
	}

	@Test
	void losingTheKeyToAConcurrentRequestUndoesThisOnesMoneyMovement() {
		EnergyPurchase winner = recorded(meter, 200_000);
		when(purchases.insertIfAbsent(any(), any(), any(), anyLong(), anyInt(), anyLong(), anyLong(), anyLong(),
				anyLong(), any(), any(), anyString(), anyString(), any()))
			.thenReturn(0);
		when(purchases.findByIdempotencyKey(anyString())).thenReturn(Optional.empty(), Optional.of(winner));

		PurchaseResult result = service.purchase(tenant, meter, "key-1", AMOUNT);

		assertThat(result.created()).isFalse();
		assertThat(result.purchase().id()).isEqualTo(winner.getId());
		assertThat(transaction.isRollbackOnly()).as("the ledger entry posted above must not commit").isTrue();
		verifyNoInteractions(credits, outbox);
		assertThat(vends()).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "SUSPENDED", "DECOMMISSIONED" })
	void aMeterThatCannotTakeCreditIsRefusedBeforeAnyMoneyMoves(String status) {
		meterIs(status);

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(MeterNotOperationalException.class)
			.hasMessageContaining(status.toLowerCase());
		verifyNoInteractions(ledger, credits, outbox);
	}

	@ParameterizedTest
	@ValueSource(strings = { "PROVISIONED", "LOW_CREDIT", "CUTOFF", "TAMPER_SUSPECTED" })
	void everyOtherStateCanBuy(String status) {
		meterIs(status);

		assertThat(service.purchase(tenant, meter, "key-1", AMOUNT).created()).isTrue();
	}

	@Test
	void aBuildingWithNoPriceCannotSell() {
		when(tariffs.findActivePricing(building)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(MeterNotOperationalException.class)
			.hasMessageContaining("no price");
		verifyNoInteractions(ledger);
	}

	@Test
	void anAmountThatBuysNoEnergyIsRefusedBeforeAnyMoneyMoves() {
		when(calculator.price(AMOUNT, pricing))
			.thenReturn(new PriceBreakdown(AMOUNT, Money.ZERO, Money.ZERO, AMOUNT, Energy.ZERO));

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("buys no energy");
		verifyNoInteractions(ledger);
	}

	@Test
	void aShortWalletStopsThePurchaseBeforeAnythingIsRecorded() {
		when(ledger.post(any())).thenThrow(new InsufficientWalletBalanceException(Money.ofNaira(5), AMOUNT));

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(InsufficientWalletBalanceException.class);
		verify(purchases, never()).insertIfAbsent(any(), any(), any(), anyLong(), anyInt(), anyLong(), anyLong(),
				anyLong(), anyLong(), any(), any(), anyString(), anyString(), any());
		verifyNoInteractions(credits, outbox);
	}

	@Test
	void someoneWhoIsNotTheCurrentTenantIsToldTheMeterDoesNotExist() {
		when(tenancies.findActiveTenancies(tenant)).thenReturn(List.of(new ActiveTenancy(UUID.randomUUID(), building,
				"Sunrise Court", UUID.randomUUID(), "Flat 2", LocalDate.now())));

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(ResourceNotFoundException.class);
		verifyNoInteractions(ledger);
	}

	@Test
	void aMeterOnNoUnitHasNoTenantToSellTo() {
		when(meters.lockForPurchase(meter)).thenReturn(view("ACTIVE", null));

		assertThatThrownBy(() -> service.purchase(tenant, meter, "key-1", AMOUNT))
			.isInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void aMissingOrOverlongKeyIsABadRequest() {
		assertThatThrownBy(() -> service.purchase(tenant, meter, " ", AMOUNT))
			.isInstanceOf(InvalidRequestException.class);
		assertThatThrownBy(() -> service.purchase(tenant, meter, "k".repeat(256), AMOUNT))
			.isInstanceOf(InvalidRequestException.class);
		verifyNoInteractions(meters);
	}

	@Test
	void theKeyIsScopedToTheTenant() {
		assertThat(EnergyPurchase.idempotencyKeyFor(tenant, "key-1")).matches("[0-9a-f]{64}")
			.isNotEqualTo(EnergyPurchase.idempotencyKeyFor(UUID.randomUUID(), "key-1"));
	}

	@Test
	void aQuoteShowsWhatThePurchaseWouldGiveAndChangesNothing() {
		when(meters.get(new CurrentUser(tenant, Role.TENANT), meter)).thenReturn(view("ACTIVE", unit));

		QuoteView quote = service.quote(tenant, meter, AMOUNT);

		assertThat(quote).isEqualTo(new QuoteView(meter, 200_000, 750, 13_953, 3_720, 182_327, 8_103, 22_500,
				24_682L, tariffVersion));
		verify(meters, never()).lockForPurchase(any());
		verifyNoInteractions(ledger, credits, outbox, purchases);
	}

	@Test
	void onlyATenantsHistoryIsNarrowedToTheirOwnPurchases() {
		List<UUID> onUnit = List.of(meter, UUID.randomUUID());
		when(meters.meterHistory(meter)).thenReturn(onUnit);
		when(purchases.findByTenantIdAndMeterIdIn(eq(tenant), eq(onUnit), any())).thenReturn(Page.empty());
		when(purchases.findByMeterIdIn(eq(onUnit), any())).thenReturn(Page.empty());

		service.history(new CurrentUser(tenant, Role.TENANT), meter, 0, 20);
		verify(purchases, never()).findByMeterIdIn(any(), any());

		service.history(new CurrentUser(landlord, Role.LANDLORD), meter, 0, 20);
		verify(purchases).findByMeterIdIn(eq(onUnit), any());
		verify(meters).get(new CurrentUser(landlord, Role.LANDLORD), meter);
	}

	@Test
	void historyOfAMeterTheCallerMayNotReadIsNeverLookedUp() {
		CurrentUser stranger = new CurrentUser(UUID.randomUUID(), Role.LANDLORD);
		when(meters.get(stranger, meter)).thenThrow(new ResourceNotFoundException("Not found."));

		assertThatThrownBy(() -> service.history(stranger, meter, 0, 20)).isInstanceOf(ResourceNotFoundException.class);
		verifyNoInteractions(purchases);
	}

	@Test
	void aQuoteFollowsThePurchaseRules() {
		when(meters.get(new CurrentUser(tenant, Role.TENANT), meter)).thenReturn(view("SUSPENDED", unit));
		assertThatThrownBy(() -> service.quote(tenant, meter, AMOUNT))
			.isInstanceOf(MeterNotOperationalException.class);

		when(meters.get(new CurrentUser(tenant, Role.TENANT), meter)).thenReturn(view("ACTIVE", UUID.randomUUID()));
		assertThatThrownBy(() -> service.quote(tenant, meter, AMOUNT)).isInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void aQuoteForAnAmountThatBuysNothingHasNoPricePerKwh() {
		when(meters.get(new CurrentUser(tenant, Role.TENANT), meter)).thenReturn(view("ACTIVE", unit));
		when(calculator.price(AMOUNT, pricing))
			.thenReturn(new PriceBreakdown(AMOUNT, Money.ZERO, Money.ZERO, AMOUNT, Energy.ZERO));

		assertThat(service.quote(tenant, meter, AMOUNT).allInKoboPerKwh()).isNull();
	}

	@Test
	void theAllInPriceIsRoundedHalfUp() {
		// 200000 kobo for 8103 Wh is 24682.2 kobo per kWh; 1 kobo for 2 Wh is exactly 500; 1 for 3 is 333.33.
		assertThat(PurchaseServiceImpl.allInKoboPerKwh(AMOUNT, Energy.ofWh(8_103))).isEqualTo(24_682L);
		assertThat(PurchaseServiceImpl.allInKoboPerKwh(Money.ofKobo(1), Energy.ofWh(2))).isEqualTo(500L);
		assertThat(PurchaseServiceImpl.allInKoboPerKwh(Money.ofKobo(1), Energy.ofWh(3))).isEqualTo(333L);
		assertThat(PurchaseServiceImpl.allInKoboPerKwh(Money.ofKobo(1), Energy.ofWh(1_999))).isEqualTo(1L);
		assertThat(PurchaseServiceImpl.allInKoboPerKwh(Money.ofKobo(1), Energy.ofWh(2_000))).as("0.5 rounds up")
			.isEqualTo(1L);
		assertThat(PurchaseServiceImpl.allInKoboPerKwh(Money.ofKobo(1), Energy.ofWh(2_001))).isZero();
	}

	private void meterIs(String status) {
		when(meters.lockForPurchase(meter)).thenReturn(view(status, unit));
	}

	private MeterView view(String status, UUID unitId) {
		return new MeterView(meter, "SIM-1", "SIMULATED", unitId, status, 0, null, 0, 5_000, NOW);
	}

	private EnergyPurchase recorded(UUID meterId, long amountKobo) {
		EnergyPurchase purchase = mock();
		when(purchase.getId()).thenReturn(UUID.randomUUID());
		when(purchase.getMeterId()).thenReturn(meterId);
		when(purchase.getAmountKobo()).thenReturn(amountKobo);
		when(purchase.getEnergyWh()).thenReturn(8_103L);
		when(purchase.getStatus()).thenReturn(PurchaseStatus.CREDIT_PUSH_PENDING);
		return purchase;
	}

}
