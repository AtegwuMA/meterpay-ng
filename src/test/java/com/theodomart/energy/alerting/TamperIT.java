package com.theodomart.energy.alerting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.alerting.serviceImpl.ReadingGapJob;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import com.theodomart.energy.vending.DeviceCommandIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The tamper rules other than the register decrease (that one is {@code TelemetryIT}), clearing a suspicion, and the
 * reading gap (M7-02, DESIGN 7.2, 8.3). Runs in the shared context with the supply and alerting consumers on.
 */
class TamperIT extends DeviceCommandIntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private static final String PASSWORD = "correct-horse-battery";

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final ReadingIngestionService readings;

	private final ReadingGapJob readingGaps;

	private String landlord;

	private UUID meter;

	private Instant start;

	@Autowired
	TamperIT(MockMvc mvc, JdbcTemplate jdbc, ReadingIngestionService readings, ReadingGapJob readingGaps) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.readings = readings;
		this.readingGaps = readingGaps;
	}

	@BeforeEach
	void anActiveMeterWithALittleCredit() throws Exception {
		landlord = landlordToken();
		String building = idOf(mvc.perform(authorised(post("/api/v1/buildings"), landlord).content("""
				{"name": "Tamper Court", "address": "9 Broad Street", "state": "Lagos", "lga": "Lagos Island"}
				""")).andExpect(status().isCreated()));
		String unit = idOf(mvc.perform(authorised(post("/api/v1/buildings/" + building + "/units"), landlord)
			.content("{\"label\": \"Shop 4\"}")).andExpect(status().isCreated()));
		meter = UUID.fromString(idOf(mvc.perform(authorised(post("/api/v1/meters"), landlord).content("""
				{"serialNumber": "SIM-%s", "gatewayType": "SIMULATED"}
				""".formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated())));
		mvc.perform(authorised(put("/api/v1/meters/" + meter + "/unit"), landlord)
			.content("{\"unitId\": \"" + unit + "\"}")).andExpect(status().isOk());
		start = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.MILLIS);
		// Credit first: the baseline reading puts the meter in service and checks its credit.
		jdbc.update("UPDATE meters SET credit_balance_wh = 100, low_credit_threshold_wh = 0 WHERE id = ?", meter);
		readings.ingest(reading(10_000, true, start));
		assertThat(meterStatus()).isEqualTo("ACTIVE");
	}

	/**
	 * Draw between the cutoff and the relay opening is billed as usual. Once the meter has reported its relay open,
	 * a rising register means power is going round it: billed, TAMPER_SUSPECTED, and a critical alert.
	 */
	@Test
	void consumptionAfterTheRelayReportedOpenSuspectsTheMeter() {
		readings.ingest(reading(10_150, true, start.plusSeconds(60)));
		assertThat(meterStatus()).isEqualTo("CUTOFF");
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.OPEN));
		readings.ingest(reading(10_160, false, start.plusSeconds(120)));
		assertThat(meterStatus()).as("drawn before the relay opened").isEqualTo("CUTOFF");

		readings.ingest(reading(10_400, false, start.plusSeconds(180)));

		assertThat(meterStatus()).isEqualTo("TAMPER_SUSPECTED");
		assertThat(creditWh()).as("all of it billed").isEqualTo(100 - 400);
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(alertTypes()).contains("TAMPER_CONSUMPTION_WHILE_CUTOFF CRITICAL"));
		assertThat(gateway.state(meter).map(DeviceState::relay)).as("still no supply without credit")
			.contains(RelayState.OPEN);
	}

	@Test
	void theLandlordClearsASuspicionToTheStateTheCreditCallsFor() throws Exception {
		jdbc.update("UPDATE meters SET credit_balance_wh = 9000, low_credit_threshold_wh = 1000 WHERE id = ?", meter);
		readings.ingest(reading(9_500, true, start.plusSeconds(60)));
		assertThat(meterStatus()).isEqualTo("TAMPER_SUSPECTED");

		mvc.perform(authorised(post("/api/v1/meters/" + meter + "/clear-tamper"), landlordToken()))
			.andExpect(status().isNotFound());
		mvc.perform(authorised(post("/api/v1/meters/" + meter + "/clear-tamper"), landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACTIVE"))
			.andExpect(jsonPath("$.creditBalanceWh").value(9000));
		assertThat(jdbc.queryForObject("""
				SELECT (payload ->> 'from') || ' ' || (payload ->> 'to') FROM audit_log
				WHERE target_id = ? AND action = 'METER_TAMPER_CLEARED'
				""", String.class, meter))
			.as("a person cleared it, so it is audited")
			.isEqualTo("TAMPER_SUSPECTED ACTIVE");
		mvc.perform(authorised(post("/api/v1/meters/" + meter + "/clear-tamper"), landlord))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(alertTypes()).containsExactly("TAMPER_REGISTER_DECREASE CRITICAL"));
	}

	/** One silence raises one alert however often the job runs, and the meter's state is left alone. */
	@Test
	void aMeterSilentForSixHoursRaisesOneReadingGapAlert() {
		jdbc.update("UPDATE meters SET last_reading_at = ? WHERE id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofHours(7))), meter);

		readingGaps.raiseForSilentMeters();
		readingGaps.raiseForSilentMeters();

		assertThat(alertTypes()).containsExactly("READING_GAP WARNING");
		assertThat(meterStatus()).isEqualTo("ACTIVE");
	}

	private MeterReading reading(long registerWh, boolean relayClosed, Instant readAt) {
		return new MeterReading(meter, registerWh, 2_300, relayClosed ? 400 : 0, relayClosed, readAt);
	}

	private String meterStatus() {
		return jdbc.queryForObject("SELECT status FROM meters WHERE id = ?", String.class, meter);
	}

	private long creditWh() {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter);
	}

	private java.util.List<String> alertTypes() {
		return jdbc.queryForList("SELECT type || ' ' || severity FROM alerts WHERE meter_id = ? ORDER BY raised_at",
				String.class, meter);
	}

	private String landlordToken() throws Exception {
		String email = "user-" + UUID.randomUUID() + "@example.com";
		mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "phone": "%s", "password": "%s", "fullName": "Bola Ade"}
				""".formatted(email, "+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000), PASSWORD)))
			.andExpect(status().isCreated());
		String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "password": "%s"}
				""".formatted(email, PASSWORD))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.accessToken");
	}

	private static String idOf(ResultActions created) throws Exception {
		return JsonPath.read(created.andReturn().getResponse().getContentAsString(), "$.id");
	}

	private static MockHttpServletRequestBuilder authorised(MockHttpServletRequestBuilder request, String token) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
	}

}
