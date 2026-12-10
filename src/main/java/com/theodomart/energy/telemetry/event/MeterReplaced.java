package com.theodomart.energy.telemetry.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A meter was replaced and its credit moved to the new one (DESIGN 17.1, M7-07). Written in the replacement's
 * transaction. The supply consumer loads the credit on the new device, and alerting raises
 * METER_REPLACED_UNBILLED_GAP when {@code unbilledGap} is true.
 *
 * @param meterId the old meter
 * @param creditMovedWh below zero if the old meter owed energy
 * @param unbilledGap true if the old meter had been silent too long for its last reading to be its final one
 * @param unbilledSince its newest reading, or when it was installed if it never reported
 */
public record MeterReplaced(UUID meterId, UUID replacementMeterId, UUID unitId, long creditMovedWh, boolean unbilledGap,
		Instant unbilledSince, Instant occurredAt) implements DomainEvent {

	public static final String TYPE = "MeterReplaced";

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
