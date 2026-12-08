package com.theodomart.energy.meter.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A reading broke a tamper rule (DESIGN 8.3, M7-02). Written in the transaction that stored the reading. Alerting
 * raises TAMPER_REGISTER_DECREASE or TAMPER_CONSUMPTION_WHILE_CUTOFF from it.
 *
 * @param unitId the unit the meter is on, or null if it is on none
 * @param rule REGISTER_DECREASE or CONSUMPTION_WHILE_CUTOFF
 * @param status the meter's status after the reading: TAMPER_SUSPECTED, or unchanged if it was not operational
 */
public record MeterTamperDetected(UUID meterId, UUID unitId, String rule, long previousRegisterWh, long registerWh,
		Instant readAt, String status, Instant occurredAt) implements DomainEvent {

	public static final String TYPE = "MeterTamperDetected";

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
