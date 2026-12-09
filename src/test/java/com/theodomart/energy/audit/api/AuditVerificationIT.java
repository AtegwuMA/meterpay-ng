package com.theodomart.energy.audit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.audit.service.AuditChainProblem;
import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.audit.service.AuditVerificationView;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Verifying the audit chain as stored in Postgres (M7-05, DESIGN 6.2). */
@AutoConfigureMockMvc
class AuditVerificationIT extends IntegrationTest {

	private static final String PASSWORD = "correct-horse-battery";

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final PasswordEncoder passwordEncoder;

	private final AuditService audit;

	private final TransactionTemplate transactions;

	private UUID adminId;

	@Autowired
	AuditVerificationIT(MockMvc mvc, JdbcTemplate jdbc, PasswordEncoder passwordEncoder, AuditService audit,
			PlatformTransactionManager transactionManager) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.passwordEncoder = passwordEncoder;
		this.audit = audit;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	/**
	 * AdminBootstrapIT expects no admin before its own startup, and this class runs first. Demoted rather than deleted:
	 * the refresh token issued at login refers to the user.
	 */
	@AfterEach
	void noAdminIsLeftBehind() {
		if (adminId != null) {
			jdbc.update("UPDATE users SET role = 'LANDLORD' WHERE id = ?", adminId);
		}
	}

	@Test
	void anAdminSeesTheWholeChainIntact() throws Exception {
		// Shared with every other integration test, so this also checks every row they wrote, read back from Postgres.
		recordOne(Map.of("amountKobo", 500_000, "note", "naïve \"quoted\" text"));
		String newest = jdbc.queryForObject("SELECT hash FROM audit_log ORDER BY seq DESC LIMIT 1", String.class);
		Integer rows = jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class);

		mvc.perform(get("/api/v1/admin/audit/verify").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.intact").value(true))
			.andExpect(jsonPath("$.rowsVerified").value(rows))
			.andExpect(jsonPath("$.headHash").value(newest))
			.andExpect(jsonPath("$.brokenAtSeq").isEmpty())
			.andExpect(jsonPath("$.problem").isEmpty())
			.andExpect(jsonPath("$.checkedAt").isNotEmpty());
	}

	@Test
	void tenantsLandlordsAndStrangersAreRefused() throws Exception {
		mvc.perform(get("/api/v1/admin/audit/verify").header(HttpHeaders.AUTHORIZATION, "Bearer " + landlord()))
			.andExpect(status().isForbidden());
		mvc.perform(get("/api/v1/admin/audit/verify")).andExpect(status().isUnauthorized());
	}

	/**
	 * Someone with the database's own powers switches the trigger off and edits a row. Done inside a transaction that
	 * is rolled back, so the shared log stays sound for the other tests.
	 */
	@Test
	void aRowEditedBehindTheTriggersBackIsFound() {
		UUID target = recordOne(Map.of("amountKobo", 500_000));
		Long seq = jdbc.queryForObject("SELECT seq FROM audit_log WHERE target_id = ?", Long.class, target);

		AuditVerificationView view = transactions.execute(status -> {
			status.setRollbackOnly();
			// Replica mode skips ordinary triggers; only a superuser may set it, which is the point.
			jdbc.execute("SET LOCAL session_replication_role = replica");
			jdbc.update("UPDATE audit_log SET payload = '{\"amountKobo\": 5000}' WHERE target_id = ?", target);
			return audit.verify();
		});

		assertThat(view.intact()).isFalse();
		assertThat(view.problem()).isEqualTo(AuditChainProblem.HASH_MISMATCH);
		assertThat(view.brokenAtSeq()).isEqualTo(seq);
		assertThat(audit.verify().intact()).isTrue();
	}

	private UUID recordOne(Map<String, ?> payload) {
		UUID target = UUID.randomUUID();
		transactions.executeWithoutResult(
				status -> audit.record(new AuditRecord(null, "TEST_STEP", "TEST", target, payload)));
		return target;
	}

	private String admin() throws Exception {
		String email = "admin-" + UUID.randomUUID() + "@example.com";
		jdbc.update("""
				INSERT INTO users (id, email, phone, password_hash, full_name, role, status, created_at, updated_at, version)
				VALUES (?, ?, ?, ?, 'Audit Admin', 'ADMIN', 'ACTIVE', now(), now(), 0)
				""", adminId = UUID.randomUUID(), email, phone(), passwordEncoder.encode(PASSWORD));
		return login(email);
	}

	private String landlord() throws Exception {
		String email = "user-" + UUID.randomUUID() + "@example.com";
		mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "phone": "%s", "password": "%s", "fullName": "Ada Obi"}
				""".formatted(email, phone(), PASSWORD))).andExpect(status().isCreated());
		return login(email);
	}

	private String login(String email) throws Exception {
		String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "password": "%s"}
				""".formatted(email, PASSWORD))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.accessToken");
	}

	private static String phone() {
		return "+234807" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000);
	}

}
