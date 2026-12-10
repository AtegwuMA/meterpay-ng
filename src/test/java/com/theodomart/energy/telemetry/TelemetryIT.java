package com.theodomart.energy.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Readings from Kafka into {@code meter_readings} and onto meter credit (M6-03, M6-04, DESIGN 8.3). The only test
 * context that runs the ingestion consumer, so no other cached context takes its partitions. It runs the alerting
 * consumer too, for the tamper alert (M7-02).
 */
@TestPropertySource(properties = { "meterpay.telemetry.ingestion.auto-startup=true",
		"meterpay.alerting.auto-startup=true" })
class TelemetryIT extends IntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private final KafkaTemplate<String, String> kafka;

	private final ReadingIngestionService ingestion;

	private final JdbcTemplate jdbc;

	private final ObjectMapper json;

	private final MeterCreditService credits;

	private final TransactionTemplate transactions;

	private UUID meter;

	@Autowired
	TelemetryIT(KafkaTemplate<String, String> kafka, ReadingIngestionService ingestion, JdbcTemplate jdbc,
			ObjectMapper json, MeterCreditService credits, PlatformTransactionManager transactionManager) {
		this.kafka = kafka;
		this.ingestion = ingestion;
		this.jdbc = jdbc;
		this.json = json;
		this.credits = credits;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	@BeforeEach
	void aMeter() {
		meter = newMeter();
	}

	@Test
	void firstReadingSetsBaselineWithoutDeduction() throws Exception {
		UUID installed = installedMeterWithCredit(20_000);
		Instant readAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);

		publish(new MeterReading(installed, 52_000, 2_300, 600, true, readAt));

		await().atMost(PATIENCE)
			.until(() -> jdbc.queryForObject("SELECT last_reading_at IS NOT NULL FROM meters WHERE id = ?",
					Boolean.class, installed));
		Map<String, Object> row = jdbc.queryForMap(
				"SELECT status, last_register_wh, credit_balance_wh FROM meters WHERE id = ?", installed);
		assertThat(row).containsEntry("status", "ACTIVE")
			.containsEntry("last_register_wh", 52_000L)
			.containsEntry("credit_balance_wh", 20_000L);
		assertThat(consumptionEntries(installed)).isZero();
	}

	@Test
	void consumptionSinceTheLastReadingIsDeductedOnce() {
		UUID installed = installedMeterWithCredit(20_000);
		Instant baseline = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(60);
		ingestion.ingest(new MeterReading(installed, 52_000, null, null, true, baseline));
		MeterReading next = new MeterReading(installed, 52_140, null, null, true, baseline.plusSeconds(60));

		assertThat(ingestion.ingest(next)).isEqualTo(IngestOutcome.STORED);
		assertThat(ingestion.ingest(next)).isEqualTo(IngestOutcome.DUPLICATE);

		assertThat(credit(installed)).isEqualTo(19_860);
		assertThat(jdbc.queryForMap(
				"SELECT delta_wh, balance_after_wh FROM meter_credit_entries WHERE meter_id = ? AND type = 'CONSUMPTION'",
				installed))
			.containsEntry("delta_wh", -140L)
			.containsEntry("balance_after_wh", 19_860L);
	}

	@Test
	void creditFallingToTheThresholdMovesTheMeterToLowCreditAndAnnouncesIt() {
		UUID installed = installedMeterWithCredit(5_100);
		Instant baseline = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(60);
		ingestion.ingest(new MeterReading(installed, 52_000, null, null, true, baseline));

		ingestion.ingest(new MeterReading(installed, 52_200, null, null, true, baseline.plusSeconds(60)));

		assertThat(credit(installed)).isEqualTo(4_900);
		assertThat(jdbc.queryForObject("SELECT status FROM meters WHERE id = ?", String.class, installed))
			.isEqualTo("LOW_CREDIT");
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'LowCredit'", Long.class,
				installed))
			.isEqualTo(1);
	}

	@Test
	void lateReadingsAndARegisterThatWentBackAreNotBilled() {
		UUID installed = installedMeterWithCredit(20_000);
		Instant baseline = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(120);
		ingestion.ingest(new MeterReading(installed, 52_000, null, null, true, baseline));

		assertThat(ingestion.ingest(new MeterReading(installed, 51_000, null, null, true, baseline.minusSeconds(60))))
			.isEqualTo(IngestOutcome.LATE);
		ingestion.ingest(new MeterReading(installed, 100, null, null, true, baseline.plusSeconds(60)));
		ingestion.ingest(new MeterReading(installed, 130, null, null, true, baseline.plusSeconds(120)));

		assertThat(credit(installed)).as("only the 30 Wh after the reset").isEqualTo(19_970);
		assertThat(jdbc.queryForObject("SELECT last_register_wh FROM meters WHERE id = ?", Long.class, installed))
			.isEqualTo(130);
	}

	/**
	 * DESIGN 8.3 step 5, M7-02: a register that went back is not billed, moves the meter to TAMPER_SUSPECTED and
	 * raises a critical alert for its landlord.
	 */
	@Test
	void registerDecreaseRaisesTamperAlert() {
		UUID installed = installedMeterWithCredit(20_000);
		Instant baseline = Instant.now().truncatedTo(ChronoUnit.MILLIS).minusSeconds(120);
		ingestion.ingest(new MeterReading(installed, 52_000, null, null, true, baseline));
		jdbc.update("UPDATE meters SET status = 'ACTIVE' WHERE id = ?", installed);

		assertThat(ingestion.ingest(new MeterReading(installed, 51_200, null, null, true, baseline.plusSeconds(60))))
			.isEqualTo(IngestOutcome.STORED);

		assertThat(credit(installed)).as("not billed").isEqualTo(20_000);
		assertThat(jdbc.queryForObject("SELECT status FROM meters WHERE id = ?", String.class, installed))
			.isEqualTo("TAMPER_SUSPECTED");
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(jdbc.queryForList("""
					SELECT type || ' ' || severity || ' ' || status || ' ' || (details ->> 'previousRegisterWh')
						|| ' ' || (details ->> 'registerWh')
					FROM alerts WHERE meter_id = ?
					""", String.class, installed)).containsExactly("TAMPER_REGISTER_DECREASE CRITICAL OPEN 52000 51200"));
		assertThat(jdbc.queryForObject("SELECT landlord_id FROM alerts WHERE meter_id = ?", UUID.class, installed))
			.isEqualTo(jdbc.queryForObject("SELECT landlord_id FROM meters WHERE id = ?", UUID.class, installed));
	}

	@Test
	void duplicateReadingIsIgnored() throws Exception {
		Instant readAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		publish(new MeterReading(meter, 52_000, 2_300, 600, true, readAt));
		// The same instant again, as a redelivery or a meter resending would: the first one stands.
		publish(new MeterReading(meter, 52_999, 2_300, 600, true, readAt));
		Instant later = readAt.plusSeconds(60);
		publish(new MeterReading(meter, 52_010, 2_300, 600, true, later));

		// Readings of one meter are consumed in order, so once the later one is in, both copies have been handled.
		await().atMost(PATIENCE).until(() -> stored(later));
		assertThat(jdbc.queryForList("SELECT register_wh FROM meter_readings WHERE meter_id = ? ORDER BY read_at",
				Long.class, meter))
			.containsExactly(52_000L, 52_010L);
	}

	@Test
	void aReadingOlderThanTheNewestIsKeptButMarkedLate() {
		Instant newest = Instant.now().truncatedTo(ChronoUnit.MILLIS);

		assertThat(ingestion.ingest(new MeterReading(meter, 52_010, null, null, true, newest)))
			.isEqualTo(IngestOutcome.STORED);
		assertThat(ingestion.ingest(new MeterReading(meter, 52_000, null, null, true, newest.minusSeconds(60))))
			.isEqualTo(IngestOutcome.LATE);
		assertThat(ingestion.ingest(new MeterReading(meter, 52_000, null, null, true, newest.minusSeconds(60))))
			.isEqualTo(IngestOutcome.DUPLICATE);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM meter_readings WHERE meter_id = ?", Long.class, meter))
			.isEqualTo(2);
	}

	@Test
	void readingsNoRetryCanFixAreRefusedAsDataErrors() {
		Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

		assertThatThrownBy(
				() -> ingestion.ingest(new MeterReading(UUID.randomUUID(), 1, null, null, true, now)))
			.as("a meter that does not exist")
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> ingestion
			.ingest(new MeterReading(meter, 1, null, null, true, Instant.parse("2001-01-01T00:00:00Z"))))
			.as("a month with no partition")
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void unreadableReadingsGoToTheDeadLetterTopicAndTheRestCarryOn() throws Exception {
		String garbled = "garbled-" + UUID.randomUUID();
		UUID unknownMeter = UUID.randomUUID();
		Instant readAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		try (KafkaConsumer<String, String> deadLetters = deadLetterConsumer()) {
			kafka.send(MeterReadingTopics.METER_READINGS, garbled, "not json").get();
			publish(new MeterReading(unknownMeter, 1, null, null, true, readAt));
			publish(new MeterReading(meter, 7, null, null, true, readAt));

			Set<String> keys = new HashSet<>();
			Instant deadline = Instant.now().plus(PATIENCE);
			while (Instant.now().isBefore(deadline) && !keys.containsAll(Set.of(garbled, unknownMeter.toString()))) {
				for (ConsumerRecord<String, String> record : deadLetters.poll(Duration.ofMillis(500))) {
					assertThat(record.headers().lastHeader("kafka_dlt-exception-fqcn")).isNotNull();
					keys.add(record.key());
				}
			}
			assertThat(keys).contains(garbled, unknownMeter.toString());
		}
		await().atMost(PATIENCE).until(() -> stored(readAt));
	}

	private void publish(MeterReading reading) throws Exception {
		kafka.send(MeterReadingTopics.METER_READINGS, reading.meterId().toString(), json.writeValueAsString(reading))
			.get();
	}

	private boolean stored(Instant readAt) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM meter_readings WHERE meter_id = ? AND read_at = ?)", Boolean.class,
				meter, Timestamp.from(readAt)));
	}

	private KafkaConsumer<String, String> deadLetterConsumer() {
		KafkaConsumer<String, String> consumer = new KafkaConsumer<>(
				Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
						ConsumerConfig.GROUP_ID_CONFIG, "telemetry-dlt-it-" + UUID.randomUUID(),
						ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
				new StringDeserializer(), new StringDeserializer());
		consumer.subscribe(List.of(MeterReadingTopics.METER_READINGS_DLT));
		return consumer;
	}

	private long credit(UUID meterId) {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meterId);
	}

	private long consumptionEntries(UUID meterId) {
		return jdbc.queryForObject(
				"SELECT count(*) FROM meter_credit_entries WHERE meter_id = ? AND type = 'CONSUMPTION'", Long.class,
				meterId);
	}

	/** A PROVISIONED meter installed on a unit, with credit recorded through the credit ledger, 5 kWh threshold. */
	private UUID installedMeterWithCredit(long creditWh) {
		UUID id = newMeter();
		UUID landlord = jdbc.queryForObject("SELECT landlord_id FROM meters WHERE id = ?", UUID.class, id);
		UUID building = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO buildings (id, landlord_id, name, address, state, lga, created_at, updated_at, version)
				VALUES (?, ?, 'Telemetry Court', '1 Test Road', 'Lagos', 'Ikeja', now(), now(), 0)
				""", building, landlord);
		UUID unit = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO units (id, building_id, label, created_at, updated_at, version)
				VALUES (?, ?, 'Flat 1', now(), now(), 0)
				""", unit, building);
		jdbc.update("UPDATE meters SET unit_id = ?, assigned_at = now(), low_credit_threshold_wh = 5000 WHERE id = ?", unit, id);
		transactions.executeWithoutResult(status -> credits.apply(new CreditChangeCommand(id,
				CreditEntryType.ADJUSTMENT, Energy.ofWh(creditWh), UUID.randomUUID())));
		return id;
	}

	private UUID newMeter() {
		UUID landlord = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO users (id, email, phone, password_hash, full_name, role, status, created_at, updated_at, version)
				VALUES (?, ?, ?, 'not-a-real-hash', 'Telemetry Landlord', 'LANDLORD', 'ACTIVE', now(), now(), 0)
				""", landlord, "landlord-" + landlord + "@example.com",
				"+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000));
		UUID id = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO meters (id, landlord_id, serial_number, gateway_type, status, last_register_wh,
					credit_balance_wh, low_credit_threshold_wh, created_at, updated_at, version)
				VALUES (?, ?, ?, 'SIMULATED', 'PROVISIONED', 0, 0, 0, now(), now(), 0)
				""", id, landlord, "TEL-" + id.toString().substring(0, 8).toUpperCase());
		return id;
	}

}
