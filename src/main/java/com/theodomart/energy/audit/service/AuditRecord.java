package com.theodomart.energy.audit.service;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One audited action (DESIGN 6.2, M7-04).
 *
 * @param actorId the user who acted, or null when the system did (a webhook, a settlement, the admin bootstrap)
 * @param action what happened, such as {@code METER_SUSPENDED}
 * @param targetType what it happened to, such as {@code METER}
 * @param payload the facts worth keeping: ids, amounts, states. Never a password, token, invite code or contact detail
 */
public record AuditRecord(UUID actorId, String action, String targetType, UUID targetId, Map<String, ?> payload) {

	public AuditRecord {
		Objects.requireNonNull(action, "action");
		Objects.requireNonNull(targetType, "targetType");
		Objects.requireNonNull(targetId, "targetId");
		payload = Map.copyOf(Objects.requireNonNull(payload, "payload"));
	}

}
