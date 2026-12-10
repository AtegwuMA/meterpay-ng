package com.theodomart.energy.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import com.theodomart.energy.gateway.serviceImpl.SimulatedReadingProducer;
import com.theodomart.energy.meter.service.InstalledMeterView;
import com.theodomart.energy.meter.service.MeterService;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Simulated meters report onto {@code meter.readings.v1} (M6-02, DESIGN 8.3). The schedule is set to an hour so only
 * the test's own calls publish.
 */
@TestPropertySource(properties = { "meterpay.gateway.simulator.readings.enabled=true",
		"meterpay.gateway.simulator.readings.interval=PT1H" })
class SimulatedReadingIT extends IntegrationTest {

	private static final Duration WAIT = Duration.ofSeconds(15);

	private final SimulatedReadingProducer producer;

	private final JdbcTemplate jdbc;

	private final ObjectMapper json;

	private final MeterService meters;

	private KafkaConsumer<String, String> consumer;

	private UUID landlord;

	private UUID building;

	@Autowired
	SimulatedReadingIT(SimulatedReadingProducer producer, JdbcTemplate jdbc, ObjectMapper json, MeterService meters) {
		this.producer = producer;
		this.jdbc = jdbc;
		this.json = json;
		this.meters = meters;
	}

	@BeforeEach
	void aLandlordWithABuildingAndAConsumer() {
		landlord = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO users (id, email, phone, password_hash, full_name, role, status, created_at, updated_at, version)
				VALUES (?, ?, ?, 'not-a-real-hash', 'Readings Landlord', 'LANDLORD', 'ACTIVE', now(), now(), 0)
				""", landlord, "landlord-" + landlord + "@example.com",
				"+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000));
		building = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO buildings (id, landlord_id, name, address, state, lga, created_at, updated_at, version)
				VALUES (?, ?, 'Reading Court', '1 Test Road', 'Lagos', 'Ikeja', now(), now(), 0)
				""", building, landlord);
		consumer = new KafkaConsumer<>(Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
				ConsumerConfig.GROUP_ID_CONFIG, "readings-it-" + UUID.randomUUID(),
				ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"), new StringDeserializer(),
				new StringDeserializer());
		consumer.subscribe(List.of(MeterReadingTopics.METER_READINGS));
	}

	@AfterEach
	void closeTheConsumer() {
		consumer.close();
	}

	@Test
	void installedSimulatedMetersReportKeyedByMeterIdAndOthersStaySilent() {
		UUID active = meter("SIMULATED", null, "ACTIVE", true);
		UUID cutOff = meter("SIMULATED", null, "CUTOFF", true);
		UUID unassigned = meter("SIMULATED", null, "PROVISIONED", false);
		UUID decommissioned = meter("SIMULATED", null, "DECOMMISSIONED", true);
		UUID tuya = meter("TUYA", "dev-" + UUID.randomUUID(), "ACTIVE", true);
		jdbc.update("UPDATE meters SET last_register_wh = 52000, last_reading_at = now() WHERE id = ?", active);
		assertThat(meters.installedMeters("SIMULATED")).extracting(InstalledMeterView::meterId)
			.contains(active, cutOff)
			.doesNotContain(unassigned, decommissioned, tuya);

		producer.publishReadings();
		Map<String, JsonNode> readings = readingsFor(Set.of(active, cutOff), Set.of(unassigned, decommissioned, tuya));

		JsonNode fromActive = readings.get(active.toString());
		assertThat(fromActive.get("meterId").asString()).isEqualTo(active.toString());
		assertThat(fromActive.get("registerWh").asLong()).as("carries on from the last reported register")
			.isEqualTo(52_000);
		assertThat(fromActive.get("relayClosed").asBoolean()).isTrue();
		assertThat(Instant.parse(fromActive.get("readAt").asString())).isBefore(Instant.now().plusSeconds(1));
		assertThat(readings.get(cutOff.toString()).get("relayClosed").asBoolean()).isFalse();
		assertThat(readings.get(cutOff.toString()).get("powerW").asInt()).isZero();
	}

	/**
	 * Polls until every expected meter has reported, keyed by meter id, and fails if a meter that must stay silent
	 * reported in the meantime. Readings from other tests' meters are ignored.
	 */
	private Map<String, JsonNode> readingsFor(Set<UUID> expected, Set<UUID> silent) {
		Map<String, JsonNode> byKey = new HashMap<>();
		Instant deadline = Instant.now().plus(WAIT);
		while (Instant.now().isBefore(deadline) && !byKey.keySet().containsAll(ids(expected))) {
			for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
				assertThat(ids(silent)).as("meters that must not report").doesNotContain(record.key());
				byKey.put(record.key(), json.readTree(record.value()));
			}
		}
		assertThat(byKey.keySet()).containsAll(ids(expected));
		return byKey;
	}

	private static Set<String> ids(Set<UUID> meters) {
		return Set.copyOf(meters.stream().map(UUID::toString).toList());
	}

	private UUID meter(String gatewayType, String deviceId, String status, boolean onAUnit) {
		UUID unit = null;
		if (onAUnit) {
			unit = UUID.randomUUID();
			jdbc.update("""
					INSERT INTO units (id, building_id, label, created_at, updated_at, version)
					VALUES (?, ?, ?, now(), now(), 0)
					""", unit, building, "Flat " + unit.toString().substring(0, 6));
		}
		UUID meter = UUID.randomUUID();
		jdbc.update("""
				INSERT INTO meters (id, landlord_id, unit_id, serial_number, gateway_type, external_device_id, status,
					last_register_wh, credit_balance_wh, low_credit_threshold_wh, assigned_at, decommissioned_at, created_at,
					updated_at, version)
				VALUES (?, ?, ?, ?, ?, ?, ?, 0, 0, 0, CASE WHEN ? THEN now() END,
					CASE WHEN ? THEN now() END, now(), now(), 0)
				""", meter, landlord, unit, "SIM-" + meter.toString().substring(0, 8).toUpperCase(), gatewayType,
				deviceId, status, onAUnit, "DECOMMISSIONED".equals(status));
		return meter;
	}

}
