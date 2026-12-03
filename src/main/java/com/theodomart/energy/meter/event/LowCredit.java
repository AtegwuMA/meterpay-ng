package com.theodomart.energy.meter.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A meter's credit fell to its low credit threshold and it moved to LOW_CREDIT (DESIGN 7.2, 8.3 step 6). Written in
 * the transaction that made the move. Alerting (M7) tells the tenant to buy before the cutoff.
 *
 * @param unitId the unit the meter is on, or null if it is on none
 */
public record LowCredit(UUID meterId, UUID unitId, long creditBalanceWh, long lowCreditThresholdWh,
		Instant occurredAt) implements DomainEvent {

	public static final String TYPE = "LowCredit";

	@Override
	public String aggregateType() {
		return "METER";
	}

	@Override
	public UUID aggregateId() {
		return meterId;
	}

	@Override
	public String eventType() {
		return TYPE;
	}

}
