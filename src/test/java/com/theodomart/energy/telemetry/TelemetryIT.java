package com.theodomart.energy.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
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
import tools.jackson.databind.ObjectMapper;

/**
 * Readings from Kafka into {@code meter_readings} (M6-03, DESIGN 8.3). The only test context that runs the ingestion
 * consumer, so no other cached context takes its partitions.
 */
@TestPropertySource(properties = "meterpay.telemetry.ingestion.auto-startup=true")
class TelemetryIT extends IntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private final KafkaTemplate<String, String> kafka;

	private final ReadingIngestionService ingestion;

	private final JdbcTemplate jdbc;

	private final ObjectMapper json;

	private UUID meter;

	@Autowired
	TelemetryIT(KafkaTemplate<String, String> kafka, ReadingIngestionService ingestion, JdbcTemplate jdbc,
			ObjectMapper json) {
		this.kafka = kafka;
		this.ingestion = ingestion;
		this.jdbc = jdbc;
		this.json = json;
	}

	@BeforeEach
	void aMeter() {
		meter = newMeter();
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
