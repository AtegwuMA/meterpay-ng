package com.theodomart.energy.telemetry.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A meter was settled at the end of a tenancy (DESIGN 17.10, M6-08): its credit is 0 and what was left was refunded.
 * Written in the settlement's transaction. Alerting (M7-01) raises an alert when {@code settledFrom} is TIMEOUT, as
 * the meter never sent a final reading.
 *
 * @param settledFrom READING, or TIMEOUT when settled from the last known reading
 */
public record MeterSettled(UUID meterId, UUID tenancyId, String settledFrom, long refundKobo, long refundedWh,
		Instant endedAt, Instant occurredAt) implements DomainEvent {

	public static final String TYPE = "MeterSettled";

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
