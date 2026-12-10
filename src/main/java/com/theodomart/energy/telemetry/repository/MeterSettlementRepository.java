package com.theodomart.energy.telemetry.repository;

import com.theodomart.energy.telemetry.service.SettledTenancy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** {@code meter_settlements} (V19, DESIGN 17.10). */
@Repository
public class MeterSettlementRepository {

	private static final String COLUMNS = "tenancy_id, meter_id, tenant_id, landlord_id, ended_at ";

	private final JdbcTemplate jdbc;

	public MeterSettlementRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Returns false if the tenancy already has a settlement: a duplicate event. */
	public boolean insertIfAbsent(UUID tenancyId, UUID meterId, UUID tenantId, UUID landlordId, Instant endedAt,
			Instant now) {
		return jdbc.update("""
				INSERT INTO meter_settlements (tenancy_id, meter_id, tenant_id, landlord_id, ended_at, status, created_at)
				VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
				ON CONFLICT (tenancy_id) DO NOTHING
				""", tenancyId, meterId, tenantId, landlordId, Timestamp.from(endedAt), Timestamp.from(now)) == 1;
	}

	public Optional<String> statusOf(UUID tenancyId) {
		return jdbc.query("SELECT status FROM meter_settlements WHERE tenancy_id = ?",
				(rs, row) -> rs.getString("status"), tenancyId).stream().findFirst();
	}

	/**
	 * Locks the meter's oldest pending settlement until the caller's transaction ends. A reading and the timeout job
	 * then cannot settle it twice.
	 */
	public Optional<Pending> lockPendingForMeter(UUID meterId) {
		return jdbc.query("SELECT " + COLUMNS + """
				FROM meter_settlements WHERE meter_id = ? AND status = 'PENDING'
				ORDER BY ended_at LIMIT 1 FOR UPDATE
				""", MeterSettlementRepository::pending, meterId).stream().findFirst();
	}

	/** Locks the settlement if it is still pending. */
	public Optional<Pending> lockPending(UUID tenancyId) {
		return jdbc.query("SELECT " + COLUMNS + """
				FROM meter_settlements WHERE tenancy_id = ? AND status = 'PENDING' FOR UPDATE
				""", MeterSettlementRepository::pending, tenancyId).stream().findFirst();
	}

	/** Pending settlements of tenancies that ended before this instant, oldest first. */
	public List<Pending> findPendingEndedBefore(Instant endedBefore) {
		return jdbc.query("SELECT " + COLUMNS + """
				FROM meter_settlements WHERE status = 'PENDING' AND ended_at < ? ORDER BY ended_at
				""", MeterSettlementRepository::pending, Timestamp.from(endedBefore));
	}

	public void markSettled(UUID tenancyId, String settledFrom, long refundKobo, long refundedWh, Instant now) {
		int updated = jdbc.update("""
				UPDATE meter_settlements
				SET status = 'SETTLED', settled_from = ?, refund_kobo = ?, refunded_wh = ?, settled_at = ?
				WHERE tenancy_id = ? AND status = 'PENDING'
				""", settledFrom, refundKobo, refundedWh, Timestamp.from(now), tenancyId);
		if (updated != 1) {
			throw new IllegalStateException("Settlement " + tenancyId + " was not pending");
		}
	}

	public List<SettledTenancy> findSettledBetween(Collection<UUID> meterIds, Instant from, Instant to) {
		return jdbc.query("""
				SELECT tenancy_id, meter_id FROM meter_settlements
				WHERE status = 'SETTLED' AND meter_id = ANY (?) AND settled_at >= ? AND settled_at < ?
				""", (rs, row) -> new SettledTenancy(rs.getObject("tenancy_id", UUID.class),
				rs.getObject("meter_id", UUID.class)), meterIds.toArray(UUID[]::new), Timestamp.from(from),
				Timestamp.from(to));
	}

	private static Pending pending(ResultSet rs, int row) throws SQLException {
		return new Pending(rs.getObject("tenancy_id", UUID.class), rs.getObject("meter_id", UUID.class),
				rs.getObject("tenant_id", UUID.class), rs.getObject("landlord_id", UUID.class),
				rs.getTimestamp("ended_at").toInstant());
	}

	public record Pending(UUID tenancyId, UUID meterId, UUID tenantId, UUID landlordId, Instant endedAt) {

	}

}
