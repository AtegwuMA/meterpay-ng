package com.theodomart.energy.telemetry;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** {@code GET /meters/{id}/readings} (M6-06, DESIGN 9): who may read a meter's history, and over what range. */
@AutoConfigureMockMvc
class MeterReadingsIT extends IntegrationTest {

	private static final String PASSWORD = "correct-horse-battery";

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private String landlord;

	private String unit;

	private String meter;

	private Instant hourAgo;

	@Autowired
	MeterReadingsIT(MockMvc mvc, JdbcTemplate jdbc) {
		this.mvc = mvc;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void aMeterOnAUnitWithReadings() throws Exception {
		landlord = landlordToken();
		String building = idOf(mvc.perform(authorised(post("/api/v1/buildings"), landlord).content("""
				{"name": "Reading Court", "address": "12 Allen Avenue", "state": "Lagos", "lga": "Ikeja"}
				""")).andExpect(status().isCreated()));
		unit = idOf(mvc.perform(authorised(post("/api/v1/buildings/" + building + "/units"), landlord)
			.content("{\"label\": \"Flat 1\"}")).andExpect(status().isCreated()));
		meter = idOf(mvc.perform(authorised(post("/api/v1/meters"), landlord).content("""
				{"serialNumber": "SIM-%s", "gatewayType": "SIMULATED"}
				""".formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated()));
		mvc.perform(authorised(put("/api/v1/meters/" + meter + "/unit"), landlord)
			.content("{\"unitId\": \"" + unit + "\"}")).andExpect(status().isOk());

		hourAgo = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
		reading(hourAgo.minus(2, ChronoUnit.DAYS), 40_000, 2_310, 300);
		reading(hourAgo, 52_000, 2_300, 450);
		reading(hourAgo.plusSeconds(60), 52_010, null, null);
		reading(hourAgo.plusSeconds(120), 52_025, 2_290, 0);
	}

	@Test
	void theLandlordSeesTheLastDayOldestFirst() throws Exception {
		mvc.perform(authorised(get(readings()), landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.meterId").value(meter))
			.andExpect(jsonPath("$.from").isNotEmpty())
			.andExpect(jsonPath("$.to").isNotEmpty())
			.andExpect(jsonPath("$.readings.length()").value(3))
			.andExpect(jsonPath("$.readings[0].readAt").value(hourAgo.toString()))
			.andExpect(jsonPath("$.readings[0].registerWh").value(52_000))
			.andExpect(jsonPath("$.readings[0].voltageDv").value(2_300))
			.andExpect(jsonPath("$.readings[0].powerW").value(450))
			.andExpect(jsonPath("$.readings[0].relayClosed").value(true))
			.andExpect(jsonPath("$.readings[1].voltageDv").doesNotExist())
			.andExpect(jsonPath("$.readings[2].registerWh").value(52_025));
	}

	@Test
	void theRangeIncludesFromAndExcludesTo() throws Exception {
		mvc.perform(authorised(get(readings()).param("from", hourAgo.toString())
			.param("to", hourAgo.plusSeconds(120).toString()), landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.from").value(hourAgo.toString()))
			.andExpect(jsonPath("$.readings.length()").value(2))
			.andExpect(jsonPath("$.readings[1].registerWh").value(52_010));

		mvc.perform(authorised(get(readings()).param("from", hourAgo.minus(3, ChronoUnit.DAYS).toString()),
				landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.readings.length()").value(4))
			.andExpect(jsonPath("$.readings[0].registerWh").value(40_000));
	}

	@Test
	void theCurrentTenantMayReadAndAFormerTenantMayNot() throws Exception {
		String tenant = tenantOf(unit);
		mvc.perform(authorised(get(readings()), tenant))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.readings.length()").value(3));

		mvc.perform(authorised(post("/api/v1/units/" + unit + "/tenancy/end"), landlord)).andExpect(status().isOk());

		mvc.perform(authorised(get(readings()), tenant)).andExpect(status().isNotFound());
	}

	@Test
	void strangersAndUnknownMetersAreNotFound() throws Exception {
		mvc.perform(authorised(get(readings()), landlordToken())).andExpect(status().isNotFound());
		mvc.perform(authorised(get("/api/v1/meters/" + UUID.randomUUID() + "/readings"), landlord))
			.andExpect(status().isNotFound());
		mvc.perform(get(readings())).andExpect(status().isUnauthorized());
	}

	@Test
	void aRangeLongerThan31DaysOrBackwardsOrUnreadableIsRefused() throws Exception {
		mvc.perform(authorised(get(readings()).param("from", "2026-10-01T00:00:00Z").param("to", "2026-11-01T00:00:01Z"),
				landlord))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mvc.perform(authorised(get(readings()).param("from", "2026-11-02T00:00:00Z").param("to", "2026-11-01T00:00:00Z"),
				landlord))
			.andExpect(status().isBadRequest());
		mvc.perform(authorised(get(readings()).param("from", "yesterday"), landlord))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	private String readings() {
		return "/api/v1/meters/" + meter + "/readings";
	}

	private void reading(Instant readAt, long registerWh, Integer voltageDv, Integer powerW) {
		jdbc.update("""
				INSERT INTO meter_readings (meter_id, register_wh, voltage_dv, power_w, relay_closed, read_at, received_at)
				VALUES (?::uuid, ?, ?, ?, true, ?, now())
				""", meter, registerWh, voltageDv, powerW, Timestamp.from(readAt));
	}

	private String tenantOf(String unitId) throws Exception {
		String body = mvc.perform(authorised(post("/api/v1/units/" + unitId + "/invites"), landlord))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		String email = uniqueEmail();
		mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "phone": "%s", "password": "%s", "fullName": "Tolu Ade", "inviteCode": "%s"}
				""".formatted(email, uniquePhone(), PASSWORD, JsonPath.read(body, "$.code"))))
			.andExpect(status().isCreated());
		return login(email);
	}

	private String landlordToken() throws Exception {
		String email = uniqueEmail();
		mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "phone": "%s", "password": "%s", "fullName": "Ada Obi"}
				""".formatted(email, uniquePhone(), PASSWORD))).andExpect(status().isCreated());
		return login(email);
	}

	private String login(String email) throws Exception {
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

	private static String uniqueEmail() {
		return "user-" + UUID.randomUUID() + "@example.com";
	}

	private static String uniquePhone() {
		return "+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000);
	}

}
