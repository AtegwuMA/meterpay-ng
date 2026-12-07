package com.theodomart.energy.alerting.service;

import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** An alert as the landlord sees it. {@code details} is the payload of the event that raised it. */
public record AlertView(UUID id, UUID meterId, String type, String severity, String status, JsonNode details,
		Instant raisedAt, Instant acknowledgedAt, Instant resolvedAt) {

}
