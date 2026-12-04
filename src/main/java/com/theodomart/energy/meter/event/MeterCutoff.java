package com.theodomart.energy.meter.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A meter moved to CUTOFF, so its relay must be opened (DESIGN 7.2, 8.3 step 6): its credit ran out, or it was
 * resumed with none left (17.9). The supply consumer opens the relay unless a purchase has restored the meter by then.
 */
public record MeterCutoff(UUID meterId, UUID unitId, long creditBalanceWh, Instant occurredAt) implements DomainEvent {

	public static final String TYPE = "MeterCutoff";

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
