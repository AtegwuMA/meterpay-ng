package com.theodomart.energy.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.identity.service.AuthTokens;
import com.theodomart.energy.identity.service.IdentityService;
import com.theodomart.energy.identity.service.InvalidCredentialsException;
import com.theodomart.energy.identity.service.InvalidCurrentPasswordException;
import com.theodomart.energy.identity.service.InvalidRefreshTokenException;
import com.theodomart.energy.identity.service.RegisterCommand;
import com.theodomart.energy.identity.service.UserView;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfigureMockMvc
class ChangePasswordIT extends IntegrationTest {

	private static final String OLD = "correct-horse-battery";

	private static final String NEW = "a-longer-better-password";

	private final ExecutorService other = Executors.newSingleThreadExecutor();

	private final MockMvc mvc;

	private final IdentityService identity;

	private final JdbcTemplate jdbc;

	private final TransactionTemplate transactions;

	private UserView user;

	@Autowired
	ChangePasswordIT(MockMvc mvc, IdentityService identity, JdbcTemplate jdbc, PlatformTransactionManager manager) {
		this.mvc = mvc;
		this.identity = identity;
		this.jdbc = jdbc;
		this.transactions = new TransactionTemplate(manager);
	}

	@BeforeEach
	void register() {
		user = newLandlord();
	}

	@AfterEach
	void stop() {
		other.shutdownNow();
	}

	@Test
	void theNewPasswordWorksTheOldOneDoesNotAndTheCallerStaysSignedIn() throws Exception {
		AuthTokens session = identity.login(user.email(), OLD);

		String body = change(session, OLD, NEW).andExpect(status().isOk())
			.andExpect(jsonPath("$.tokenType").value("Bearer"))
			.andExpect(jsonPath("$.expiresIn").value(900))
			.andExpect(jsonPath("$.refreshTokenExpiresIn").value(30 * 24 * 3600))
			.andReturn()
			.getResponse()
			.getContentAsString();

		mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + JsonPath.read(body, "$.accessToken")))
			.andExpect(status().isOk());
		assertThat(identity.refresh(JsonPath.read(body, "$.refreshToken"))).isNotNull();
		assertThat(identity.login(user.email(), NEW)).isNotNull();
		assertThatThrownBy(() -> identity.login(user.email(), OLD)).isInstanceOf(InvalidCredentialsException.class);
	}

	@Test
	void everyOtherSessionEndsButOnlyThisUsers() throws Exception {
		AuthTokens phone = identity.login(user.email(), OLD);
		AuthTokens laptop = identity.refresh(identity.login(user.email(), OLD).refreshToken());
		AuthTokens somebodyElse = identity.login(newLandlord().email(), OLD);

		change(phone, OLD, NEW).andExpect(status().isOk());

		assertThatThrownBy(() -> identity.refresh(phone.refreshToken()))
			.isInstanceOf(InvalidRefreshTokenException.class);
		assertThatThrownBy(() -> identity.refresh(laptop.refreshToken()))
			.isInstanceOf(InvalidRefreshTokenException.class);
		assertThat(identity.refresh(somebodyElse.refreshToken())).isNotNull();
		assertThat(liveTokens()).as("the caller's new session").isOne();
	}

	@Test
	void aWrongCurrentPasswordIs422AndChangesNothing() throws Exception {
		AuthTokens session = identity.login(user.email(), OLD);

		change(session, "not-the-password", NEW).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("INVALID_CURRENT_PASSWORD"));

		assertThat(identity.login(user.email(), OLD)).isNotNull();
		assertThat(identity.refresh(session.refreshToken())).isNotNull();
	}

	/** The last is 40 characters but 80 bytes, which BCrypt would cut short without saying so. */
	@ParameterizedTest
	@ValueSource(strings = { "", "too-short", "éééééééééééééééééééééééééééééééééééééééé" })
	void aNewPasswordOutsideTheRulesIs400AndChangesNothing(String bad) throws Exception {
		AuthTokens session = identity.login(user.email(), OLD);

		change(session, OLD, bad).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

		assertThat(identity.refresh(session.refreshToken())).isNotNull();
	}

	/** BCrypt reads 72 bytes, so without a check a longer guess that starts with the password would pass. */
	@Test
	void aCurrentPasswordThatOnlyStartsWithTheRealOneIsWrong() {
		String longest = "p".repeat(72);
		identity.changePassword(user.id(), OLD, longest);

		assertThatThrownBy(() -> identity.changePassword(user.id(), longest + "x", NEW))
			.isInstanceOf(InvalidCurrentPasswordException.class);
	}

	@Test
	void itNeedsAValidTokenOfAnActiveUser() throws Exception {
		AuthTokens session = identity.login(user.email(), OLD);
		mvc.perform(post("/api/v1/me/password").contentType(MediaType.APPLICATION_JSON).content(body(OLD, NEW)))
			.andExpect(status().isUnauthorized());

		jdbc.update("UPDATE users SET status = 'DISABLED' WHERE id = ?", user.id());

		change(session, OLD, NEW).andExpect(status().isUnauthorized());
	}

	@Test
	void aLoginWithTheOldPasswordDuringTheChangeStartsNoSession() throws Exception {
		CompletableFuture<AuthTokens> login = duringAnOpenTransaction(() -> identity.changePassword(user.id(), OLD, NEW),
				() -> identity.login(user.email(), OLD));

		assertThatThrownBy(() -> login.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
			.hasCauseInstanceOf(InvalidCredentialsException.class);
		assertThat(liveTokens()).isOne();
	}

	@Test
	void aRefreshDuringTheChangeDoesNotSurviveIt() throws Exception {
		AuthTokens stolen = identity.login(user.email(), OLD);

		CompletableFuture<AuthTokens> refresh = duringAnOpenTransaction(
				() -> identity.changePassword(user.id(), OLD, NEW), () -> identity.refresh(stolen.refreshToken()));

		assertThatThrownBy(() -> refresh.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
			.hasCauseInstanceOf(InvalidRefreshTokenException.class);
		assertThat(liveTokens()).isOne();
	}

	/** The token the refresh is about to commit is invisible to the change, so the change has to wait for it. */
	@Test
	void aChangeDuringARefreshEndsTheSessionThatRefreshReturns() throws Exception {
		AuthTokens stolen = identity.login(user.email(), OLD);
		AuthTokens[] rotated = new AuthTokens[1];

		CompletableFuture<AuthTokens> change = duringAnOpenTransaction(
				() -> rotated[0] = identity.refresh(stolen.refreshToken()),
				() -> identity.changePassword(user.id(), OLD, NEW));

		change.get(30, TimeUnit.SECONDS);
		assertThatThrownBy(() -> identity.refresh(rotated[0].refreshToken()))
			.isInstanceOf(InvalidRefreshTokenException.class);
		assertThat(liveTokens()).isOne();
	}

	/** Runs {@code second} on another thread while {@code first} has done its work but not committed, then commits. */
	private CompletableFuture<AuthTokens> duringAnOpenTransaction(Supplier<AuthTokens> first,
			Supplier<AuthTokens> second) {
		return transactions.execute(status -> {
			first.get();
			CompletableFuture<AuthTokens> running = CompletableFuture.supplyAsync(second, other);
			assertThatThrownBy(() -> running.get(1, TimeUnit.SECONDS)).as("waits for the first to commit")
				.isInstanceOf(TimeoutException.class);
			return running;
		});
	}

	private int liveTokens() {
		return jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL",
				Integer.class, user.id());
	}

	private UserView newLandlord() {
		return identity.registerLandlord(new RegisterCommand("password-" + UUID.randomUUID() + "@example.com",
				"+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000), OLD, "Ada Obi"));
	}

	private ResultActions change(AuthTokens session, String current, String next) throws Exception {
		return mvc.perform(post("/api/v1/me/password")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken().value())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(current, next)));
	}

	private static String body(String current, String next) {
		return "{\"currentPassword\": \"%s\", \"newPassword\": \"%s\"}".formatted(current, next);
	}

}
