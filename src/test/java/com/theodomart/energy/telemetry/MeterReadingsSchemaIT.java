package com.theodomart.energy.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.telemetry.config.ReadingPartitionProperties;
import com.theodomart.energy.telemetry.serviceImpl.MeterReadingPartitionJob;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The partitioned {@code meter_readings} table and the job that keeps it partitioned ahead (M6-01, DESIGN 6.2). */
class MeterReadingsSchemaIT extends IntegrationTest {

	/** Far enough ahead that no other test or run of the job reaches it; dropped after each test. */
	private static final int FUTURE_YEAR = 2091;

	private final JdbcTemplate jdbc;

	private UUID meter;

	@Autowired
	MeterReadingsSchemaIT(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@BeforeEach
	void aMeter() {
		UUID landlord = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO users (id, email, phone, password_hash, full_name, role, status, created_at, updated_at, version)
				VALUES (?, ?, ?, 'not-a-real-hash', 'Reading Landlord', 'LANDLORD', 'ACTIVE', now(), now(), 0)
				""", landlord, "landlord-" + landlord + "@example.com",
				"+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000));
		meter = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO meters (id, landlord_id, serial_number, gateway_type, status, last_register_wh,
					credit_balance_wh, low_credit_threshold_wh, created_at, updated_at, version)
				VALUES (?, ?, ?, 'SIMULATED', 'PROVISIONED', 0, 0, 0, now(), now(), 0)
				""", meter, landlord, "READ-" + meter.toString().substring(0, 8).toUpperCase());
	}

	@AfterEach
	void dropTheFuturePartitions() {
		for (int month = 1; month <= 12; month++) {
			jdbc.execute("DROP TABLE IF EXISTS " + partitionName(YearMonth.of(FUTURE_YEAR, month)));
		}
	}

	@Test
	void theMigrationPartitionedThisMonthAndTheNextThree() {
		YearMonth current = YearMonth.now(ZoneOffset.UTC);
		for (int i = 0; i <= 3; i++) {
			assertThat(partitionExists(current.plusMonths(i))).as("partition for %s", current.plusMonths(i)).isTrue();
		}
	}

	@Test
	void aReadingIsStoredInItsMonthsPartition() {
		Instant readAt = Instant.now().truncatedTo(ChronoUnit.MICROS);

		insertReading(readAt, 12_345);

		assertThat(jdbc.queryForObject(
				"SELECT tableoid::regclass::text FROM meter_readings WHERE meter_id = ? AND read_at = ?",
				String.class, meter, Timestamp.from(readAt)))
			.isEqualTo(partitionName(YearMonth.from(readAt.atZone(ZoneOffset.UTC))));
	}

	@Test
	void aDuplicateReadingIsRefusedByTheKeyAndSkippedOnConflict() {
		Instant readAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
		insertReading(readAt, 12_345);

		assertThatThrownBy(() -> insertReading(readAt, 99_999)).isInstanceOf(DataIntegrityViolationException.class)
			// Postgres reports the partition's copy of the key, such as meter_readings_2026_12_pkey.
			.hasMessageContaining("duplicate key")
			.hasMessageContaining("Key (meter_id, read_at)");
		int inserted = jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, relay_closed, read_at, received_at)
				VALUES (?, 99999, true, ?, now())
				ON CONFLICT (meter_id, read_at) DO NOTHING
				""", meter, Timestamp.from(readAt));

		assertThat(inserted).isZero();
		assertThat(jdbc.queryForObject("SELECT register_wh FROM meter_readings WHERE meter_id = ?", Long.class, meter))
			.isEqualTo(12_345L);
	}

	@Test
	void impossibleValuesAndUnknownMetersAreRefused() {
		Instant readAt = Instant.now().truncatedTo(ChronoUnit.MICROS);

		assertThatThrownBy(() -> insertReading(readAt, -1)).hasMessageContaining("ck_meter_readings_register");
		assertThatThrownBy(() -> jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, voltage_dv, relay_closed, read_at, received_at)
				VALUES (?, 0, -2300, true, ?, now())
				""", meter, Timestamp.from(readAt))).hasMessageContaining("ck_meter_readings_voltage");
		assertThatThrownBy(() -> jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, power_w, relay_closed, read_at, received_at)
				VALUES (?, 0, -5, true, ?, now())
				""", meter, Timestamp.from(readAt))).hasMessageContaining("ck_meter_readings_power");
		assertThatThrownBy(() -> jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, relay_closed, read_at, received_at)
				VALUES (?, 0, true, ?, now())
				""", UUID.randomUUID(), Timestamp.from(readAt))).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void aReadingForAMonthWithoutAPartitionIsRefused() {
		assertThatThrownBy(() -> insertReading(Instant.parse("2001-01-01T00:00:00Z"), 1))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("no partition");
	}

	@Test
	void theJobCreatesMissingPartitionsOnceWithUtcMonthBounds() {
		MeterReadingPartitionJob job = jobAt(Instant.parse(FUTURE_YEAR + "-06-15T10:00:00Z"));

		assertThat(job.ensurePartitions()).containsExactly(YearMonth.of(FUTURE_YEAR, 6), YearMonth.of(FUTURE_YEAR, 7),
				YearMonth.of(FUTURE_YEAR, 8), YearMonth.of(FUTURE_YEAR, 9));
		assertThat(job.ensurePartitions()).isEmpty();

		insertReading(Instant.parse(FUTURE_YEAR + "-09-30T23:59:59Z"), 1);
		assertThatThrownBy(() -> insertReading(Instant.parse(FUTURE_YEAR + "-10-01T00:00:00Z"), 2))
			.hasMessageContaining("no partition");
	}

	@Test
	void instancesRunningTheJobTogetherCreateEachPartitionOnce() throws Exception {
		Instant now = Instant.parse(FUTURE_YEAR + "-02-10T08:00:00Z");
		int instances = 4;
		ExecutorService pool = Executors.newFixedThreadPool(instances);
		CountDownLatch start = new CountDownLatch(1);
		try {
			List<Future<List<YearMonth>>> runs = new ArrayList<>();
			for (int i = 0; i < instances; i++) {
				Callable<List<YearMonth>> run = () -> {
					start.await();
					return jobAt(now).ensurePartitions();
				};
				runs.add(pool.submit(run));
			}
			start.countDown();

			List<YearMonth> created = new ArrayList<>();
			for (Future<List<YearMonth>> run : runs) {
				created.addAll(run.get());
			}
			assertThat(created).containsExactlyInAnyOrder(YearMonth.of(FUTURE_YEAR, 2), YearMonth.of(FUTURE_YEAR, 3),
					YearMonth.of(FUTURE_YEAR, 4), YearMonth.of(FUTURE_YEAR, 5));
		}
		finally {
			pool.shutdownNow();
		}
	}

	private MeterReadingPartitionJob jobAt(Instant now) {
		return new MeterReadingPartitionJob(jdbc, new ReadingPartitionProperties(Duration.ofHours(12), 3),
				Clock.fixed(now, ZoneOffset.UTC));
	}

	private void insertReading(Instant readAt, long registerWh) {
		jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, voltage_dv, power_w, relay_closed, read_at, received_at)
				VALUES (?, ?, 2300, 450, true, ?, now())
				""", meter, registerWh, Timestamp.from(readAt));
	}

	private boolean partitionExists(YearMonth month) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM pg_inherits
					WHERE inhparent = 'meter_readings'::regclass AND inhrelid::regclass::text = ?)
				""", Boolean.class, partitionName(month)));
	}

	private static String partitionName(YearMonth month) {
		return "meter_readings_%d_%02d".formatted(month.getYear(), month.getMonthValue());
	}

}
