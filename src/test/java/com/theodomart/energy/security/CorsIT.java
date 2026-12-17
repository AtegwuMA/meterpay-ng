package com.theodomart.energy.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theodomart.energy.IntegrationTest;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** What a browser is told when a script on another site calls the API (DESIGN 11). */
@AutoConfigureMockMvc
@TestPropertySource(properties = { "meterpay.security.cors.allowed-origins=https://app.example.com,http://localhost:5173",
		"meterpay.security.rate-limits.per-minute.global=20" })
class CorsIT extends IntegrationTest {

	private static final String APP = "https://app.example.com";

	private final MockMvc mvc;

	private final RequestMappingHandlerMapping endpoints;

	@Autowired
	CorsIT(MockMvc mvc, @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping endpoints) {
		this.mvc = mvc;
		this.endpoints = endpoints;
	}

	@Test
	void aPreflightFromAnAllowedOriginNeedsNoToken() throws Exception {
		for (String origin : new String[] { APP, "http://localhost:5173" }) {
			preflight(origin, "POST", "authorization,content-type,idempotency-key,x-correlation-id")
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600"))
				.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
		}
	}

	/** A new endpoint with a verb that is not allowed yet would work everywhere except in a browser. */
	@Test
	void everyVerbTheApiUsesIsAllowed() throws Exception {
		Set<String> verbs = new TreeSet<>();
		endpoints.getHandlerMethods().forEach((mapping, method) -> {
			if (mapping.getPatternValues().stream().anyMatch(path -> path.startsWith("/api/"))) {
				mapping.getMethodsCondition().getMethods().forEach(verb -> verbs.add(verb.name()));
			}
		});

		assertThat(verbs).contains("GET", "POST");
		for (String verb : verbs) {
			preflight(APP, verb, "authorization").andExpect(status().isOk());
		}
	}

	@Test
	void anotherOriginIsRefusedAndGetsNoHeaders() throws Exception {
		for (String origin : new String[] { "https://evil.example.com", "http://app.example.com",
				"https://app.example.com:8443", "null" }) {
			preflight(origin, "POST", "authorization").andExpect(status().isForbidden())
				.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
			mvc.perform(get("/api/v1/me").header(HttpHeaders.ORIGIN, origin))
				.andExpect(status().isForbidden())
				.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
		}
	}

	/** Or the web app could not tell that it has to sign in again. */
	@Test
	void aRefusedTokenIsReadableByTheApp() throws Exception {
		mvc.perform(get("/api/v1/me").header(HttpHeaders.ORIGIN, APP).header(HttpHeaders.AUTHORIZATION, "Bearer nonsense"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, APP));
	}

	@Test
	void aRateLimitAndItsRetryAfterAreReadableByTheApp() throws Exception {
		ResultActions last = fromOneIp();
		for (int i = 0; i < 60 && last.andReturn().getResponse().getStatus() == 401; i++) {
			last = fromOneIp();
		}

		last.andExpect(status().isTooManyRequests())
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER))
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, APP));
		assertThat(last.andReturn().getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS))
			.contains("Retry-After", "Location", "X-Correlation-Id");
	}

	/** Paystack, mobile apps and Swagger UI on the API's own address are not cross-origin. */
	@Test
	void callersThatAreNotAnotherWebsiteAreUnaffected() throws Exception {
		mvc.perform(post("/api/v1/webhooks/paystack").contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(get("/api/v1/me").header(HttpHeaders.ORIGIN, "http://localhost"))
			.andExpect(status().isUnauthorized())
			.andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
	}

	private ResultActions preflight(String origin, String verb, String headers) throws Exception {
		return mvc.perform(options("/api/v1/me").header(HttpHeaders.ORIGIN, origin)
			.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, verb)
			.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, headers));
	}

	private ResultActions fromOneIp() throws Exception {
		return mvc.perform(get("/api/v1/me").header(HttpHeaders.ORIGIN, APP).with(request -> {
			request.setRemoteAddr("203.0.113.77");
			return request;
		}));
	}

}
