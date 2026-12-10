package com.theodomart.energy.telemetry.service;

import com.theodomart.energy.gateway.service.MeterReading;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Settling a meter when its tenancy ends (DESIGN 17.10, M6-08). */
public interface SettlementService {

	/**
	 * Records that the unit's meter must be settled and opens its relay, so the tenant draws nothing more. Nothing is
	 * refunded yet: that waits for the final reading. A unit without a meter has nothing to settle. Safe to repeat: a
	 * settled tenancy is left alone, and opening an open relay changes nothing.
	 */
	void begin(UUID tenancyId, UUID unitId, UUID tenantId, UUID landlordId, Instant endedAt);

	/**
	 * Settles the meter's pending settlement if this stored reading is its final one: taken with the relay open, or
	 * after the tenancy ended. Runs in the reading's transaction, after the reading's consumption was deducted.
	 *
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	void settleIfFinal(MeterReading reading);

	/**
	 * Settles, on the last known reading, every pending settlement whose final reading has not come within the
	 * timeout. Each is logged as needing attention.
	 *
	 * @return how many were settled
	 */
	int settleOverdue();

	/**
	 * Tenancies settled on these meters from {@code from} (included) to {@code to} (not included). One query. No access
	 * check: for reports.
	 */
	List<SettledTenancy> settledBetween(Collection<UUID> meterIds, Instant from, Instant to);

}
