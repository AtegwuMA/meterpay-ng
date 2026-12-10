package com.theodomart.energy.meter.service;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.UUID;

/** {@code meter} is null until the landlord installs one on the unit. */
public record TenantTenancyView(UUID tenancyId, UUID buildingId, String buildingName, UUID unitId, String unitLabel,
		LocalDate startsOn, TenantMeterView meter) {

	public record TenantMeterView(UUID id, String serialNumber,
		@Schema(allowableValues = { "PROVISIONED", "ACTIVE", "LOW_CREDIT", "CUTOFF", "TAMPER_SUSPECTED", "SUSPENDED",
				"DECOMMISSIONED" }) String status, long creditBalanceWh) {

	}

}
