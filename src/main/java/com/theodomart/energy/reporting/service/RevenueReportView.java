package com.theodomart.energy.reporting.service;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/** What tenants bought and what of it is the landlord's. {@code from} is included, {@code to} is not. */
public record RevenueReportView(UUID buildingId, YearMonth period, Instant from, Instant to, Revenue total,
		List<UnitRevenue> units) {

	public record UnitRevenue(UUID unitId, String label, Revenue revenue) {
	}

	/**
	 * @param grossKobo what tenants paid: VAT, the platform's fee and the landlord's net share
	 * @param refundedKobo the landlord's part of refunds at tenancy ends in the period, whenever the energy was bought
	 * @param revenueKobo {@code netKobo} less {@code refundedKobo}, so below zero if more was refunded than sold
	 */
	public record Revenue(long purchases, long energyWh, long grossKobo, long vatKobo, long feeKobo, long netKobo,
			long refundedKobo, long revenueKobo) {

		public static final Revenue NONE = new Revenue(0, 0, 0, 0, 0, 0, 0, 0);

		public Revenue plus(Revenue other) {
			return new Revenue(Math.addExact(purchases, other.purchases), Math.addExact(energyWh, other.energyWh),
					Math.addExact(grossKobo, other.grossKobo), Math.addExact(vatKobo, other.vatKobo),
					Math.addExact(feeKobo, other.feeKobo), Math.addExact(netKobo, other.netKobo),
					Math.addExact(refundedKobo, other.refundedKobo), Math.addExact(revenueKobo, other.revenueKobo));
		}

	}

}
