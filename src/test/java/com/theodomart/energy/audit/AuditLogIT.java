package com.theodomart.energy.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.audit.serviceImpl.AuditHash;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** The audit log against real Postgres (M7-04, DESIGN 6.2): chain order, concurrent writers, append only. */
@AutoConfigureMockMvc
class AuditLogIT extends IntegrationTest {

	private static final String PASSWORD = "correct-horse-battery";

	private final AuditService audit;

	private final JdbcTemplate jdbc;

	private final TransactionTemplate transactions;

	private final ObjectMapper json;

	private final MockMvc mvc;

	@Autowired
	AuditLogIT(AuditService audit, JdbcTemplate jdbc, PlatformTransactionManager transactionManager, ObjectMapper json,
			MockMvc mvc) {
		this.audit = audit;
		this.jdbc = jdbc;
		this.transactions = new TransactionTemplate(transactionManager);
		this.json = json;
		this.mvc = mvc;
	}

	@Test
	void eachRowFollowsTheOneBeforeIt() {
		UUID target = UUID.randomUUID();

		for (int i = 0; i < 3; i++) {
			int step = i;
			transactions.executeWithoutResult(
					status -> audit.record(new AuditRecord(null, "TEST_STEP", "TEST", target, Map.of("step", step))));
		}

		List<Map<String, Object>> rows = jdbc.queryForList(
				"SELECT prev_hash, hash, payload::text AS payload FROM audit_log WHERE target_id = ? ORDER BY seq",
				target);
		assertThat(rows).hasSize(3);
		assertThat(rows.get(1).get("prev_hash")).isEqualTo(rows.get(0).get("hash"));
		assertThat(rows.get(2).get("prev_hash")).isEqualTo(rows.get(1).get("hash"));
		assertThat(rows.get(2).get("payload")).isEqualTo("{\"step\": 2}");
		assertEveryStoredRowHashesToItsHash();
	}

	/** Without the lock, writers that read the same newest hash would fork the chain, and the unique index refuses. */
	@Test
	void concurrentWritersStillFormOneChain() throws Exception {
		UUID target = UUID.randomUUID();
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Callable<Void>> writers = new ArrayList<>();
			for (int writer = 0; writer < 8; writer++) {
				int id = writer;
				writers.add(() -> {
					for (int i = 0; i < 5; i++) {
						int step = i;
						transactions.executeWithoutResult(status -> audit
							.record(new AuditRecord(null, "TEST_STEP", "TEST", target, Map.of("writer", id, "step", step))));
					}
					return null;
				});
			}
			for (Future<Void> done : pool.invokeAll(writers)) {
				done.get();
			}
		}
		finally {
			pool.shutdown();
		}

		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE target_id = ?", Long.class, target))
			.isEqualTo(40);
		assertEveryStoredRowHashesToItsHash();
	}

	/** The record must commit or roll back with the action it describes, so there has to be a transaction. */
	@Test
	void recordingOutsideATransactionIsRefused() {
		assertThatThrownBy(() -> audit.record(new AuditRecord(null, "TEST_STEP", "TEST", UUID.randomUUID(), Map.of())))
			.isInstanceOf(IllegalTransactionStateException.class);
	}

	@Test
	void theDatabaseRefusesToChangeARow() {
		UUID target = recordOne();

		assertThatThrownBy(() -> jdbc.update("UPDATE audit_log SET action = 'OTHER' WHERE target_id = ?", target))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("audit_immutable");
	}

	@Test
	void theDatabaseRefusesToDeleteARow() {
		UUID target = recordOne();

		assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_log WHERE target_id = ?", target))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("audit_immutable");
	}

	@Test
	void aLandlordsMeterAndTariffActionsAreRecordedAgainstThem() throws Exception {
		String token = landlordToken();
		String building = idOf(mvc.perform(authorised(post("/api/v1/buildings"), token).content("""
				{"name": "Audit Court", "address": "3 Marina", "state": "Lagos", "lga": "Lagos Island"}
				""")).andExpect(status().isCreated()));
		String unit = idOf(mvc.perform(authorised(post("/api/v1/buildings/" + building + "/units"), token)
			.content("{\"label\": \"Flat 1\"}")).andExpect(status().isCreated()));
		UUID meter = UUID.fromString(idOf(mvc.perform(authorised(post("/api/v1/meters"), token).content("""
				{"serialNumber": "SIM-%s", "gatewayType": "SIMULATED"}
				""".formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated())));
		mvc.perform(authorised(put("/api/v1/meters/" + meter + "/unit"), token)
			.content("{\"unitId\": \"" + unit + "\"}")).andExpect(status().isOk());
		Instant from = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
		UUID version = UUID.fromString(idOf(mvc.perform(authorised(post("/api/v1/buildings/" + building + "/tariffs"),
				token).content("{\"rateKoboPerKwh\": 25000, \"effectiveFrom\": \"" + from + "\"}"))
			.andExpect(status().isCreated())));
		UUID landlord = jdbc.queryForObject("SELECT landlord_id FROM meters WHERE id = ?", UUID.class, meter);

		assertThat(jdbc.queryForList(
				"SELECT action || ' ' || actor_id FROM audit_log WHERE target_id = ? ORDER BY seq", String.class, meter))
			.containsExactly("METER_REGISTERED " + landlord, "METER_ASSIGNED " + landlord);
		assertThat(jdbc.queryForObject("SELECT payload ->> 'unitId' FROM audit_log WHERE target_id = ? AND action = ?",
				String.class, meter, "METER_ASSIGNED"))
			.isEqualTo(unit);
		assertThat(jdbc.queryForObject("SELECT payload ->> 'rateKoboPerKwh' FROM audit_log WHERE target_id = ?",
				String.class, version))
			.isEqualTo("25000");
	}

	private UUID recordOne() {
		UUID target = UUID.randomUUID();
		transactions.executeWithoutResult(
				status -> audit.record(new AuditRecord(null, "TEST_STEP", "TEST", target, Map.of())));
		return target;
	}

	/**
	 * Walks the whole table, whatever other tests wrote: every row must point at the row before it and hash, as read
	 * back from Postgres, to the hash stored with it, as {@code /admin/audit/verify} checks (M7-05).
	 */
	private void assertEveryStoredRowHashesToItsHash() {
		String expectedPrev = AuditHash.GENESIS;
		for (Map<String, Object> row : jdbc.queryForList("""
				SELECT id, actor_id, action, target_type, target_id, payload::text AS payload, prev_hash, hash,
					occurred_at
				FROM audit_log ORDER BY seq
				""")) {
			assertThat(row.get("prev_hash")).as("row %s", row.get("id")).isEqualTo(expectedPrev);
			String recomputed = AuditHash.of(json, (String) row.get("prev_hash"), (UUID) row.get("id"),
					(UUID) row.get("actor_id"), (String) row.get("action"), (String) row.get("target_type"),
					(UUID) row.get("target_id"), json.readTree((String) row.get("payload")),
					((java.sql.Timestamp) row.get("occurred_at")).toInstant());
			assertThat(recomputed).as("row %s", row.get("id")).isEqualTo(row.get("hash"));
			expectedPrev = (String) row.get("hash");
		}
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
