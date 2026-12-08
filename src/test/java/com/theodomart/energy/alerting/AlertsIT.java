package com.theodomart.energy.alerting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import com.theodomart.energy.vending.DeviceCommandIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
 * Alerts (M7-01, DESIGN 6.2 and 9): raised by the alerting consumer from the events a meter's readings write, and
 * managed by the meter's landlord. Runs in the shared context that has the consumer switched on.
 */
class AlertsIT extends DeviceCommandIntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private static final String PASSWORD = "correct-horse-battery";

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final ReadingIngestionService readings;

	private final AlertService alerts;

	private String landlord;

	private UUID meter;

	@Autowired
	AlertsIT(MockMvc mvc, JdbcTemplate jdbc, ReadingIngestionService readings, AlertService alerts) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.readings = readings;
		this.alerts = alerts;
	}

	@BeforeEach
	void anActiveMeterWithSomeCredit() throws Exception {
		landlord = landlordToken();
		String building = idOf(mvc.perform(authorised(post("/api/v1/buildings"), landlord).content("""
				{"name": "Alert Court", "address": "3 Awolowo Road", "state": "Lagos", "lga": "Eti-Osa"}
				""")).andExpect(status().isCreated()));
		String unit = idOf(mvc.perform(authorised(post("/api/v1/buildings/" + building + "/units"), landlord)
			.content("{\"label\": \"Flat 2\"}")).andExpect(status().isCreated()));
		meter = UUID.fromString(idOf(mvc.perform(authorised(post("/api/v1/meters"), landlord).content("""
				{"serialNumber": "SIM-%s", "gatewayType": "SIMULATED"}
				""".formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated())));
		mvc.perform(authorised(put("/api/v1/meters/" + meter + "/unit"), landlord)
			.content("{\"unitId\": \"" + unit + "\"}")).andExpect(status().isOk());
		jdbc.update("""
				UPDATE meters SET status = 'ACTIVE', credit_balance_wh = 1000, low_credit_threshold_wh = 500
				WHERE id = ?
				""", meter);
	}

	@Test
	void lowCreditAndCutoffRaiseAlertsForTheMetersLandlord() throws Exception {
		runTheCreditDown();

		ResultActions list = mvc.perform(authorised(get("/api/v1/alerts?status=OPEN"), landlord))
			.andExpect(status().isOk());
		list.andExpect(jsonPath("$.content[0].type").value("CUTOFF"))
			.andExpect(jsonPath("$.content[0].severity").value("WARNING"))
			.andExpect(jsonPath("$.content[0].status").value("OPEN"))
			.andExpect(jsonPath("$.content[0].meterId").value(meter.toString()))
			.andExpect(jsonPath("$.content[0].details.creditBalanceWh").value(-100))
			.andExpect(jsonPath("$.content[1].type").value("LOW_CREDIT"))
			.andExpect(jsonPath("$.content[1].severity").value("INFO"))
			.andExpect(jsonPath("$.content[1].details.creditBalanceWh").value(400))
			.andExpect(jsonPath("$.content[1].details.lowCreditThresholdWh").value(500))
			.andExpect(jsonPath("$.totalElements").value(2));

		// M7-03: the landlord hears of the cutoff, not of the low credit, which is for the tenant (this unit has none).
		UUID owner = jdbc.queryForObject("SELECT landlord_id FROM meters WHERE id = ?", UUID.class, meter);
		verify(notifications, timeout(PATIENCE.toMillis()))
			.send(argThat(n -> n.recipientId().equals(owner) && "CUTOFF".equals(n.topic())));
		verify(notifications, never())
			.send(argThat(n -> n.recipientId().equals(owner) && "LOW_CREDIT".equals(n.topic())));
	}

	@Test
	void landlordAcknowledgesThenResolvesAnAlert() throws Exception {
		String alert = runTheCreditDown().getFirst();

		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/acknowledge"), landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACKNOWLEDGED"))
			.andExpect(jsonPath("$.acknowledgedAt").isNotEmpty());
		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/acknowledge"), landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACKNOWLEDGED"));
		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/resolve"), landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("RESOLVED"))
			.andExpect(jsonPath("$.resolvedAt").isNotEmpty());
		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/resolve"), landlord)).andExpect(status().isOk());
		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/acknowledge"), landlord))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));

		mvc.perform(authorised(get("/api/v1/alerts?status=RESOLVED"), landlord))
			.andExpect(jsonPath("$.content[0].id").value(alert))
			.andExpect(jsonPath("$.totalElements").value(1));
		mvc.perform(authorised(get("/api/v1/alerts?status=OPEN"), landlord))
			.andExpect(jsonPath("$.totalElements").value(1));
	}

	@Test
	void anotherLandlordsAlertIsNotFound() throws Exception {
		String alert = runTheCreditDown().getFirst();
		String stranger = landlordToken();

		mvc.perform(authorised(get("/api/v1/alerts"), stranger))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.totalElements").value(0));
		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/acknowledge"), stranger))
			.andExpect(status().isNotFound());
		mvc.perform(authorised(post("/api/v1/alerts/" + alert + "/resolve"), stranger))
			.andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("SELECT status FROM alerts WHERE id = ?::uuid", String.class, alert))
			.isEqualTo("OPEN");
	}

	@Test
	void redeliveredEventRaisesOneAlert() {
		RaiseAlertCommand command = new RaiseAlertCommand(UUID.randomUUID(), meter, "CUTOFF",
				"{\"meterId\": \"" + meter + "\"}", Instant.now());

		assertThat(alerts.raise(command)).isTrue();
		assertThat(alerts.raise(command)).isFalse();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM alerts WHERE source_event_id = ?", Long.class,
				command.sourceEventId()))
			.isEqualTo(1);
	}

	@Test
	void unknownStatusIsRejected() throws Exception {
		mvc.perform(authorised(get("/api/v1/alerts?status=SNOOZED"), landlord)).andExpect(status().isBadRequest());
	}

	/**
	 * 600 Wh takes the meter to 400 Wh, under its threshold of 500 (LowCredit); 500 Wh more takes it to -100
	 * (MeterCutoff). Waits for both alerts and returns their ids, newest first.
	 */
	private List<String> runTheCreditDown() throws Exception {
		Instant start = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.MILLIS);
		readings.ingest(reading(20_000, start));
		readings.ingest(reading(20_600, start.plusSeconds(30)));
		readings.ingest(reading(21_100, start.plusSeconds(60)));
		await().atMost(PATIENCE)
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM alerts WHERE meter_id = ?", Long.class, meter) == 2);
		String body = mvc.perform(authorised(get("/api/v1/alerts"), landlord))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return JsonPath.read(body, "$.content[*].id");
	}

	private MeterReading reading(long registerWh, Instant readAt) {
		return new MeterReading(meter, registerWh, 2_300, 400, true, readAt);
	}

	private String landlordToken() throws Exception {
		String email = "user-" + UUID.randomUUID() + "@example.com";
		mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "phone": "%s", "password": "%s", "fullName": "Ngozi Eze"}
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
