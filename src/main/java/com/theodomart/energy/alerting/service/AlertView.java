package com.theodomart.energy.alerting.service;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** An alert as the landlord sees it. {@code details} is the payload of the event that raised it. */
public record AlertView(UUID id, UUID meterId,
		@Schema(allowableValues = { "LOW_CREDIT", "CUTOFF", "SETTLED_WITHOUT_FINAL_READING", "TAMPER_REGISTER_DECREASE",
				"TAMPER_CONSUMPTION_WHILE_CUTOFF", "READING_GAP", "METER_REPLACED_UNBILLED_GAP" }) String type,
		@Schema(allowableValues = { "INFO", "WARNING", "CRITICAL" }) String severity,
		@Schema(allowableValues = { "OPEN", "ACKNOWLEDGED", "RESOLVED" }) String status,
		@Schema(implementation = Object.class, description = "The event that raised it. Its fields depend on type.")
		JsonNode details,
		Instant raisedAt, Instant acknowledgedAt, Instant resolvedAt) {

}
