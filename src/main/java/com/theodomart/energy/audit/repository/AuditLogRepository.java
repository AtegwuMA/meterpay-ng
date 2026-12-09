package com.theodomart.energy.audit.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** {@code audit_log} (V22) through plain SQL: rows are only ever appended, and there is no delete (ArchUnit rule 4). */
@Repository
public class AuditLogRepository {

	// Any fixed number works, as long as nothing else uses it for an advisory lock: "MPAUDIT1" in ASCII.
	static final long CHAIN_LOCK = 0x4D50415544495431L;

	private final JdbcTemplate jdbc;

	public AuditLogRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Held until the caller's transaction ends, so one writer at a time reads the newest hash and appends. */
	public void lockChain() {
		jdbc.query("SELECT pg_advisory_xact_lock(?)", rs -> null, CHAIN_LOCK);
	}

	/** The newest row's hash, or empty for an empty log. */
	public List<String> newestHash() {
		return jdbc.queryForList("SELECT hash FROM audit_log ORDER BY seq DESC LIMIT 1", String.class);
	}

	/** Up to {@code limit} rows after {@code afterSeq}, in chain order. Keyset paging, so a long log is never held whole. */
	public List<AuditLogRow> pageAfter(long afterSeq, int limit) {
		return jdbc.query("""
				SELECT seq, id, actor_id, action, target_type, target_id, payload::text AS payload, prev_hash, hash,
					occurred_at
				FROM audit_log WHERE seq > ? ORDER BY seq LIMIT ?
				""", (rs, n) -> new AuditLogRow(rs.getLong("seq"), rs.getObject("id", UUID.class),
				rs.getObject("actor_id", UUID.class), rs.getString("action"), rs.getString("target_type"),
				rs.getObject("target_id", UUID.class), rs.getString("payload"), rs.getString("prev_hash"),
				rs.getString("hash"), rs.getTimestamp("occurred_at").toInstant()), afterSeq, limit);
	}

	public void insert(UUID id, UUID actorId, String action, String targetType, UUID targetId, String payloadJson,
			String prevHash, String hash, Instant occurredAt) {
		jdbc.update("""
				INSERT INTO audit_log (id, actor_id, action, target_type, target_id, payload, prev_hash, hash, occurred_at)
				VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)
				""", id, actorId, action, targetType, targetId, payloadJson, prevHash, hash, Timestamp.from(occurredAt));
	}

}
