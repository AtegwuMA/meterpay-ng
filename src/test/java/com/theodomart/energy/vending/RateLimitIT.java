package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.identity.service.IdentityService;
import com.theodomart.energy.identity.service.RegisterCommand;
import com.theodomart.energy.ledger.service.LedgerService;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Which requests count against which limit (DESIGN 11, M8-01). The limits are small, so a test uses one up before any of
 * it refills; that production has the design's numbers is RateLimitPropertiesTest's business.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = { "meterpay.security.rate-limits.per-minute.global=60",
		"meterpay.security.rate-limits.per-minute.login=2", "meterpay.security.rate-limits.per-minute.register=4",
		"meterpay.security.rate-limits.per-minute.refresh=2",
		"meterpay.security.rate-limits.per-minute.password=2", "meterpay.security.rate-limits.per-minute.money=3" })
class RateLimitIT extends IntegrationTest {

	private final MockMvc mvc;

	private final LedgerService ledger;

	private final IdentityService identity;

	@Autowired
	RateLimitIT(MockMvc mvc, LedgerService ledger, IdentityService identity) {
		this.mvc = mvc;
		this.ledger = ledger;
		this.identity = identity;
	}

	@Test
	void loginIsLimitedPerIpAndEmail() throws Exception {
		String ip = newIp();
		String email = "user-" + UUID.randomUUID() + "@example.com";
		login(ip, email).andExpect(status().isUnauthorized());
		login(ip, "  " + email.toUpperCase()).andExpect(status().isUnauthorized());

		ResultActions refused = login(ip, email);

		refused.andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			.andExpect(jsonPath("$.type").value("https://meterpay.theodomart.com/problems/rate-limited"))
			.andExpect(jsonPath("$.traceId").isNotEmpty());
		assertThat(retryAfter(refused)).isBetween(1, 30);
		login(ip, "someone-else@example.com").andExpect(status().isUnauthorized());
		login(newIp(), email).andExpect(status().isUnauthorized());
	}

	@Test
	void registerAndRefreshAreLimitedPerIp() throws Exception {
		String ip = newIp();
		for (int i = 0; i < 4; i++) {
			register(ip).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("INVALID_INVITE_CODE"));
		}
		register(ip).andExpect(status().isTooManyRequests());
		register(newIp()).andExpect(status().isUnprocessableContent());

		refresh(ip).andExpect(status().isUnauthorized());
		refresh(ip).andExpect(status().isUnauthorized());
		refresh(ip).andExpect(status().isTooManyRequests());
	}

	@Test
	void topUpsAndPurchasesShareOneLimitPerUser() throws Exception {
		PurchaseScenario s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(1_000_000);
		s.buy(s.tenant, s.meter, "buy-1", 100_000).andExpect(status().isCreated());
		// A replay costs nothing but still counts.
		s.buy(s.tenant, s.meter, "buy-1", 100_000).andExpect(status().isOk());
		s.buy(s.tenant, s.meter, "buy-2", 100_000).andExpect(status().isCreated());
		long balance = ledger.wallet(s.tenantId).balanceKobo();

		ResultActions refused = s.buy(s.tenant, s.meter, "buy-3", 100_000);
		refused.andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));
		mvc.perform(authorised(post("/api/v1/wallet/top-ups"), s.tenant).header("Idempotency-Key", "top-1")
			.content("{\"amountKobo\": 100000}")).andExpect(status().isTooManyRequests());

		assertThat(ledger.wallet(s.tenantId).balanceKobo()).isEqualTo(balance);
		mvc.perform(authorised(get("/api/v1/wallet"), s.tenant)).andExpect(status().isOk());
		String neighbour = s.tenantOf(s.newUnit("Flat 2"));
		s.buy(neighbour, s.meter, "buy-1", 100_000).andExpect(status().isNotFound());
	}

	/** Or a stolen access token could be used to guess the password. */
	@Test
	void passwordChangesAreLimitedPerUserWhateverTheIp() throws Exception {
		String token = newUsersToken();
		changePassword(newIp(), token).andExpect(status().isUnprocessableContent());
		changePassword(newIp(), token).andExpect(status().isUnprocessableContent());

		changePassword(newIp(), token).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"));
		changePassword(newIp(), newUsersToken()).andExpect(status().isUnprocessableContent());
	}

	/** Straight from the service, because registering over HTTP would use up the limit the other tests share. */
	private String newUsersToken() {
		String email = "user-" + UUID.randomUUID() + "@example.com";
		identity.registerLandlord(new RegisterCommand(email,
				"+234803" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000), "correct-horse-battery", "Ada Obi"));
		return identity.login(email, "correct-horse-battery").accessToken().value();
	}

	private ResultActions changePassword(String ip, String token) throws Exception {
		return mvc.perform(authorised(from(ip, post("/api/v1/me/password")), token)
			.content("{\"currentPassword\": \"a-wrong-guess\", \"newPassword\": \"a-longer-better-password\"}"));
	}

	/** Counted before authentication, so requests with no token, or a bad one, use it up too. */
	@Test
	void everythingFromOneIpIsLimited() throws Exception {
		String ip = newIp();
		int passed = 0;
		ResultActions last = mvc.perform(from(ip, get("/api/v1/me")));
		while (last.andReturn().getResponse().getStatus() == 401 && passed < 120) {
			passed++;
			last = mvc.perform(from(ip, get("/api/v1/me")));
		}

		last.andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			.andExpect(jsonPath("$.instance").value("/api/v1/me"));
		assertThat(passed).as("60, and what came back meanwhile").isBetween(60, 119);
		assertThat(retryAfter(last)).isEqualTo(1);
		mvc.perform(from(newIp(), get("/api/v1/me"))).andExpect(status().isUnauthorized());
	}

	private ResultActions login(String ip, String email) throws Exception {
		return mvc.perform(from(ip, post("/api/v1/auth/login"))
			.content("{\"email\": \"%s\", \"password\": \"wrong-password\"}".formatted(email)));
	}

	private ResultActions register(String ip) throws Exception {
		return mvc.perform(from(ip, post("/api/v1/auth/register")).content("""
				{"email": "user-%s@example.com", "phone": "+234803%d", "password": "correct-horse-battery",
				"fullName": "Tolu Ade", "inviteCode": "WRONG-CODE"}
				""".formatted(UUID.randomUUID(), ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000))));
	}

	private ResultActions refresh(String ip) throws Exception {
		return mvc.perform(from(ip, post("/api/v1/auth/refresh")).content("{\"refreshToken\": \"nonsense\"}"));
	}

	private static MockHttpServletRequestBuilder from(String ip, MockHttpServletRequestBuilder request) {
		return request.contentType(MediaType.APPLICATION_JSON).with(r -> {
			r.setRemoteAddr(ip);
			return r;
		});
	}

	private static String newIp() {
		ThreadLocalRandom random = ThreadLocalRandom.current();
		return "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(256);
	}

	private static int retryAfter(ResultActions refused) {
		return Integer.parseInt(refused.andReturn().getResponse().getHeader(HttpHeaders.RETRY_AFTER));
	}

}
