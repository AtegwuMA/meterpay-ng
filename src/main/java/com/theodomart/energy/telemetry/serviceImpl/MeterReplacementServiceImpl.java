package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.common.error.IllegalStateTransitionException;
import com.theodomart.energy.meter.service.MeterReplacement;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.config.ReplacementProperties;
import com.theodomart.energy.telemetry.event.MeterReplaced;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository;
import com.theodomart.energy.telemetry.service.MeterReplacementService;
import com.theodomart.energy.telemetry.service.MeterReplacementView;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MeterReplacementServiceImpl implements MeterReplacementService {

	private static final Logger log = LoggerFactory.getLogger(MeterReplacementServiceImpl.class);

	private final MeterService meters;

	private final MeterCreditService credits;

	private final MeterSettlementRepository settlements;

	private final OutboxWriter outbox;

	private final AuditService audit;

	private final ReplacementProperties properties;

	private final Clock clock;

	public MeterReplacementServiceImpl(MeterService meters, MeterCreditService credits,
			MeterSettlementRepository settlements, OutboxWriter outbox, AuditService audit,
			ReplacementProperties properties, Clock clock) {
		this.meters = meters;
		this.credits = credits;
		this.settlements = settlements;
		this.outbox = outbox;
		this.audit = audit;
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	@Transactional
	public MeterReplacementView replace(UUID landlordId, UUID meterId, RegisterMeterCommand command) {
		// Locks the old meter first, then its settlement, the order a reading and the timeout job take them in.
		MeterReplacement replacement = meters.replace(landlordId, meterId, command);
		if (settlements.lockPendingForMeter(meterId).isPresent()) {
			// The credit belongs to the tenant who left. Moving it would leave their settlement nothing to refund.
			throw new IllegalStateTransitionException("This meter is still being settled for the tenancy that ended."
					+ " Replace it once the settlement is done, at most a few hours after the tenancy ended.");
		}
		UUID newMeterId = replacement.replacement().id();
		long creditWh = replacement.replaced().creditBalanceWh();
		moveCredit(meterId, newMeterId, creditWh);

		Instant now = clock.instant();
		boolean gap = replacement.unbilledSince().isBefore(now.minus(properties.gapThreshold()));
		outbox.write(new MeterReplaced(meterId, newMeterId, replacement.replacement().unitId(), creditWh, gap,
				replacement.unbilledSince(), now));
		MeterView meter = meters.get(new CurrentUser(landlordId, Role.LANDLORD), newMeterId);
		audit.record(new AuditRecord(landlordId, "METER_REPLACED", "METER", meterId,
				Map.of("replacementMeterId", newMeterId, "serialNumber", meter.serialNumber(), "gatewayType",
						meter.gatewayType(), "lastRegisterWh", replacement.replaced().lastRegisterWh(), "creditMovedWh",
						creditWh, "unbilledGap", gap, "unbilledSince", replacement.unbilledSince().toString())));
		log.info("Meter replaced: meterId={} replacementMeterId={} creditMovedWh={} unbilledGap={} unbilledSince={}",
				meterId, newMeterId, creditWh, gap, replacement.unbilledSince());
		return new MeterReplacementView(meterId, meter, creditWh, gap, replacement.unbilledSince());
	}

	/**
	 * Two ADJUSTMENT entries, each referring to the other meter. A meter is replaced once and replaces one meter, so
	 * both references are unique. A debt moves too: a new meter is not a way out of it.
	 */
	private void moveCredit(UUID from, UUID to, long creditWh) {
		if (creditWh == 0) {
			return;
		}
		credits.apply(new CreditChangeCommand(from, CreditEntryType.ADJUSTMENT, Energy.ofWh(-creditWh), to));
		credits.apply(new CreditChangeCommand(to, CreditEntryType.ADJUSTMENT, Energy.ofWh(creditWh), from));
	}

}
