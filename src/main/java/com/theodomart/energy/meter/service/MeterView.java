package com.theodomart.energy.meter.service;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** Status and gateway are strings because other modules read this view and may not depend on meter.domain. */
public record MeterView(UUID id, String serialNumber,
		@Schema(allowableValues = { "SIMULATED", "TUYA" }) String gatewayType, UUID unitId,
		@Schema(allowableValues = { "PROVISIONED", "ACTIVE", "LOW_CREDIT", "CUTOFF", "TAMPER_SUSPECTED", "SUSPENDED",
				"DECOMMISSIONED" }) String status,
		long lastRegisterWh, Instant lastReadingAt, long creditBalanceWh, long lowCreditThresholdWh,
		Instant createdAt) {

}
