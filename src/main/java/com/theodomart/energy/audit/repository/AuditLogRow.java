package com.theodomart.energy.audit.repository;

import java.time.Instant;
import java.util.UUID;

/** One stored row, as read back, with the payload as Postgres prints its JSONB. */
public record AuditLogRow(long seq, UUID id, UUID actorId, String action, String targetType, UUID targetId,
		String payloadJson, String prevHash, String hash, Instant occurredAt) {

}
