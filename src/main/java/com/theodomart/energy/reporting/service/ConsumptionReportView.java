package com.theodomart.energy.reporting.service;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/** Energy deducted from tenants' credit. {@code from} is included, {@code to} is not. */
public record ConsumptionReportView(UUID buildingId, YearMonth period, Instant from, Instant to, long consumedWh,
		List<UnitConsumption> units) {

	public record UnitConsumption(UUID unitId, String label, long consumedWh) {
	}

}
