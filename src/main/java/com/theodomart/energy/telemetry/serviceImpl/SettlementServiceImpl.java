package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.tx.AfterCommit;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.meter.service.MeterDeviceView;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.telemetry.config.SettlementProperties;
import com.theodomart.energy.telemetry.event.MeterSettled;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository.Pending;
import com.theodomart.energy.telemetry.service.SettledTenancy;
import com.theodomart.energy.telemetry.service.SettlementService;
import com.theodomart.energy.vending.service.CreditSettlementCommand;
import com.theodomart.energy.vending.service.CreditSettlementService;
import com.theodomart.energy.vending.service.CreditSettlementView;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Not @Transactional as a whole: the relay is commanded outside any transaction (DESIGN 8.1). */
@Service
public class SettlementServiceImpl implements SettlementService {

	static final String FROM_READING = "READING";

	static final String FROM_TIMEOUT = "TIMEOUT";

	private static final Logger log = LoggerFactory.getLogger(SettlementServiceImpl.class);

	private final MeterSettlementRepository settlements;

	private final MeterService meters;

	private final CreditSettlementService credits;

	private final MeterGateway gateway;

	private final OutboxWriter outbox;

	private final SettlementProperties properties;

	private final TransactionTemplate transactions;

	private final Clock clock;

	private final MeterRegistry metrics;

	private final AuditService audit;

	public SettlementServiceImpl(MeterSettlementRepository settlements, MeterService meters,
			CreditSettlementService credits, MeterGateway gateway, OutboxWriter outbox, SettlementProperties properties,
			AuditService audit, PlatformTransactionManager transactionManager, Clock clock, MeterRegistry metrics) {
		this.audit = audit;
		this.settlements = settlements;
		this.meters = meters;
		this.credits = credits;
		this.gateway = gateway;
		this.outbox = outbox;
		this.properties = properties;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
		this.metrics = metrics;
	}

	@Override
	public void begin(UUID tenancyId, UUID unitId, UUID tenantId, UUID landlordId, Instant endedAt) {
		Optional<MeterView> meter = meters.findOnUnit(unitId);
		if (meter.isEmpty()) {
			log.info("Tenancy ended on a unit without a meter, nothing to settle: tenancyId={} unitId={}", tenancyId,
					unitId);
			return;
		}
		UUID meterId = meter.get().id();
		// The meter's lock keeps a replacement (M7-07) from carrying the credit away while its settlement is recorded.
		Optional<Boolean> recorded = transactions.execute(status -> {
			if ("DECOMMISSIONED".equals(meters.lockForSettlement(meterId).status())) {
				return Optional.empty();
			}
			return Optional.of(settlements.insertIfAbsent(tenancyId, meterId, tenantId, landlordId, endedAt,
					clock.instant()));
		});
		if (recorded.isEmpty()) {
			log.info("Meter replaced while its tenancy ended, settling the new one: tenancyId={} meterId={}", tenancyId,
					meterId);
			begin(tenancyId, unitId, tenantId, landlordId, endedAt);
			return;
		}
		boolean created = recorded.get();
		if (!created && settlements.statusOf(tenancyId).filter("SETTLED"::equals).isPresent()) {
			log.info("Tenancy end already settled: tenancyId={} meterId={}", tenancyId, meterId);
			return;
		}
		MeterDeviceView device = meters.device(meterId);
		if ("DECOMMISSIONED".equals(device.status())) {
			log.info("Settlement pending, meter decommissioned so no relay command: tenancyId={} meterId={}", tenancyId,
					meterId);
			return;
		}
		// Off before anything is refunded, so the tenant cannot draw on credit that is about to be paid back.
		gateway.setRelay(new MeterDevice(device.meterId(), device.gatewayType(), device.externalDeviceId()),
				RelayState.OPEN);
		log.info("Settlement pending, relay opened: tenancyId={} meterId={}", tenancyId, meterId);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void settleIfFinal(MeterReading reading) {
		settlements.lockPendingForMeter(reading.meterId())
			.filter(pending -> !reading.relayClosed() || reading.readAt().isAfter(pending.endedAt()))
			.ifPresent(pending -> settle(pending, FROM_READING));
	}

	@Override
	public int settleOverdue() {
		Instant endedBefore = clock.instant().minus(properties.timeout());
		int settled = 0;
		for (Pending overdue : settlements.findPendingEndedBefore(endedBefore)) {
			try {
				Boolean done = transactions.execute(status -> {
					// The meter first, as a reading takes it, so the two cannot deadlock.
					meters.lockForSettlement(overdue.meterId());
					return settlements.lockPending(overdue.tenancyId()).map(pending -> {
						settle(pending, FROM_TIMEOUT);
						return true;
					}).orElse(false);
				});
				if (Boolean.TRUE.equals(done)) {
					settled++;
					// Needs a person: the meter sent no final reading. MeterSettled raises the alert (M7-01).
					log.warn("Settled without a final reading: tenancyId={} meterId={} endedAt={}",
							overdue.tenancyId(), overdue.meterId(), overdue.endedAt());
				}
			}
			catch (RuntimeException ex) {
				// The next run tries again; one bad settlement must not hold up the others.
				log.error("Settlement failed, will retry: tenancyId={} meterId={}", overdue.tenancyId(),
						overdue.meterId(), ex);
			}
		}
		return settled;
	}

	private void settle(Pending pending, String from) {
		MeterView meter = meters.lockForSettlement(pending.meterId());
		CreditSettlementView result = credits.settle(new CreditSettlementCommand(pending.tenancyId(),
				pending.tenantId(), pending.landlordId(), pending.meterId(), meter.creditBalanceWh()));
		// Credit is now 0: an ACTIVE or LOW_CREDIT meter goes to CUTOFF, so the unit stays off until a new tenant buys.
		meters.checkCreditThresholds(pending.meterId(), Energy.ZERO);
		Instant now = clock.instant();
		settlements.markSettled(pending.tenancyId(), from, result.refundKobo(), result.refundedWh(), now);
		outbox.write(new MeterSettled(pending.meterId(), pending.tenancyId(), from, result.refundKobo(),
				result.refundedWh(), pending.endedAt(), now));
		// Actor null: the final reading or the timeout settled it, not a person. Recorded even with nothing refunded,
		// because the meter's credit was still zeroed.
		audit.record(new AuditRecord(null, "TENANCY_SETTLED", "TENANCY", pending.tenancyId(),
				Map.of("meterId", pending.meterId(), "tenantId", pending.tenantId(), "settledFrom", from,
						"refundKobo", result.refundKobo(), "refundedWh", result.refundedWh())));
		AfterCommit.run(() -> metrics.counter("meterpay.settlements", "from", from).increment());
		log.info("Meter settled at tenancy end: tenancyId={} meterId={} from={} refundKobo={} refundedWh={}",
				pending.tenancyId(), pending.meterId(), from, result.refundKobo(), result.refundedWh());
	}

	@Override
	@Transactional(readOnly = true)
	public List<SettledTenancy> settledBetween(Collection<UUID> meterIds, Instant from, Instant to) {
		return settlements.findSettledBetween(meterIds, from, to);
	}

}
