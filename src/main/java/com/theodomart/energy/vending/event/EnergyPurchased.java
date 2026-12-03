package com.theodomart.energy.vending.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A tenant bought energy and the cloud balance has it (DESIGN 8.2). Written in the same transaction as the purchase,
 * so it is published exactly when the purchase is real. The credit push (M5-05) sends the energy to the meter.
 *
 * @param meterWasCutOff the meter was CUTOFF before this purchase, so its relay must be closed again
 */
public record EnergyPurchased(UUID purchaseId, UUID tenantId, UUID meterId, long amountKobo, long energyWh,
		boolean meterWasCutOff, Instant purchasedAt) implements DomainEvent {

	public static final String TYPE = "EnergyPurchased";

	@Override
	public String aggregateType() {
		return "ENERGY_PURCHASE";
	}

	@Override
	public UUID aggregateId() {
		return purchaseId;
	}

	@Override
	public String eventType() {
		return TYPE;
	}

}
