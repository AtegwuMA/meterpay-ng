package com.theodomart.energy.telemetry.repository;

import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.telemetry.service.MeterReadingView;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * {@code meter_readings} through plain SQL: it is partitioned and keyed by (meter_id, read_at), and readings are only
 * ever inserted, so an entity would add nothing but a composite id class.
 */
@Repository
public class MeterReadingRepository {

	private final JdbcTemplate jdbc;

	public MeterReadingRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Returns false if the meter already has a reading at that instant (the key decides, ADR-0007). */
	public boolean insertIfAbsent(MeterReading reading, Instant receivedAt) {
		return jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, voltage_dv, power_w, relay_closed, read_at, received_at)
				VALUES (?, ?, ?, ?, ?, ?, ?)
				ON CONFLICT (meter_id, read_at) DO NOTHING
				""", reading.meterId(), reading.registerWh(), reading.voltageDv(), reading.powerW(),
				reading.relayClosed(), Timestamp.from(reading.readAt()), Timestamp.from(receivedAt)) == 1;
	}

	/** The meter's readings in {@code [from, to)}, oldest first. The key's index serves both the filter and the order. */
	public List<MeterReadingView> findBetween(UUID meterId, Instant from, Instant to) {
		return jdbc.query("""
				SELECT read_at, register_wh, voltage_dv, power_w, relay_closed FROM meter_readings
				WHERE meter_id = ? AND read_at >= ? AND read_at < ?
				ORDER BY read_at
				""", (rs, row) -> new MeterReadingView(rs.getTimestamp("read_at").toInstant(), rs.getLong("register_wh"),
				rs.getObject("voltage_dv", Integer.class), rs.getObject("power_w", Integer.class),
				rs.getBoolean("relay_closed")), meterId, Timestamp.from(from), Timestamp.from(to));
	}

	/** Whether the meter has a reading taken after this instant. */
	public boolean hasReadingAfter(UUID meterId, Instant readAt) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM meter_readings WHERE meter_id = ? AND read_at > ?)", Boolean.class,
				meterId, Timestamp.from(readAt)));
	}

}
