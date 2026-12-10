package com.theodomart.energy.common.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.alerting.domain.AlertSeverity;
import com.theodomart.energy.alerting.domain.AlertStatus;
import com.theodomart.energy.alerting.domain.AlertType;
import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.meter.domain.GatewayType;
import com.theodomart.energy.meter.domain.MeterStatus;
import com.theodomart.energy.payment.domain.PaymentStatus;
import com.theodomart.energy.property.domain.TenancyStatus;
import com.theodomart.energy.vending.domain.PurchaseStatus;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Holds the published document to what the API really does (M8-05), for every endpoint, future ones included. */
@AutoConfigureMockMvc
class OpenApiDocumentIT extends IntegrationTest {

	private final MockMvc mvc;

	private final JsonMapper json;

	private JsonNode api;

	@Autowired
	OpenApiDocumentIT(MockMvc mvc, JsonMapper json) {
		this.mvc = mvc;
		this.json = json;
	}

	private record Endpoint(String method, String path, JsonNode spec) {

		boolean needsToken() {
			return !spec.has("security") || !spec.get("security").isEmpty();
		}

		JsonNode response(int status) {
			return spec.path("responses").path(Integer.toString(status));
		}

		List<String> codes(int status) {
			return new ArrayList<>(
					response(status).path("content").path("application/problem+json").path("examples").propertyNames());
		}

		@Override
		public String toString() {
			return method + " " + path;
		}

	}

	@BeforeEach
	void readTheDocument() throws Exception {
		api = json.readTree(mvc.perform(get("/v3/api-docs"))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsByteArray());
	}

	@Test
	void everyEndpointIsDescribed() {
		List<String> tags = api.get("tags").valueStream().map(tag -> tag.get("name").asString()).toList();

		assertThat(endpoints()).hasSizeGreaterThan(30).allSatisfy(endpoint -> {
			assertThat(endpoint.spec().path("summary").asString("")).as("summary of " + endpoint).isNotBlank();
			assertThat(endpoint.spec().path("description").asString("")).as("who may call " + endpoint)
				.containsAnyOf("Role: ", "Any signed-in user.", "No token needed.");
			assertThat(endpoint.spec().get("tags")).as("one known tag on " + endpoint).hasSize(1);
			assertThat(tags).contains(endpoint.spec().get("tags").get(0).asString());
			assertThat(endpoint.spec().path("parameters").valueStream().map(p -> p.get("name").asString()))
				.as("parameters of " + endpoint)
				.doesNotContain("user", "currentUser", "http");
		});
	}

	/** Asks the real security rules, so an endpoint opened or closed there without its docs fails here. */
	@Test
	void anEndpointIsDocumentedAsPublicExactlyWhenItIs() throws Exception {
		for (Endpoint endpoint : endpoints()) {
			String path = endpoint.path().replaceAll("\\{\\w+}", UUID.randomUUID().toString());
			String body = mvc
				.perform(request(HttpMethod.valueOf(endpoint.method().toUpperCase(Locale.ROOT)), path)
					.contentType(MediaType.APPLICATION_JSON)
					.content("{}"))
				.andReturn()
				.getResponse()
				.getContentAsString();

			// By the detail, as the webhook answers 401 itself when the signature is missing.
			assertThat(body.contains("Authentication is required to access this resource.")).as(endpoint.toString())
				.isEqualTo(endpoint.needsToken());
		}
		assertThat(api.at("/components/securitySchemes/bearerAuth/scheme").asString()).isEqualTo("bearer");
		assertThat(api.at("/security/0").has("bearerAuth")).isTrue();
	}

	@Test
	void everyEndpointDocumentsItsErrorsAsProblems() {
		for (Endpoint endpoint : endpoints()) {
			assertThat(endpoint.codes(429)).as(endpoint.toString()).containsExactly("RATE_LIMITED");
			assertThat(endpoint.response(429).path("headers").has("Retry-After")).isTrue();
			assertThat(endpoint.codes(500)).as(endpoint.toString()).containsExactly("INTERNAL_ERROR");
			if (endpoint.needsToken()) {
				assertThat(endpoint.codes(401)).as(endpoint.toString()).containsExactly("UNAUTHENTICATED");
			}
			if (endpoint.path().contains("{")) {
				assertThat(endpoint.codes(404)).as(endpoint.toString()).containsExactly("NOT_FOUND");
			}
			if (endpoint.spec().path("description").asString().contains("Role: ")) {
				assertThat(endpoint.codes(403)).as(endpoint.toString()).containsExactly("FORBIDDEN");
			}
			endpoint.spec().path("responses").propertyStream().forEach(response -> {
				boolean error = response.getKey().charAt(0) != '2';
				assertThat(response.getValue().path("content").has("application/problem+json"))
					.as(endpoint + " " + response.getKey())
					.isEqualTo(error);
			});
		}
	}

	@Test
	void everyErrorCodeHasAnExampleThatMatchesIt() {
		for (ErrorCode code : ErrorCode.values()) {
			JsonNode example = api.path("components").path("examples").path(code.name()).path("value");

			assertThat(example.path("code").asString()).isEqualTo(code.name());
			assertThat(example.path("status").asInt()).isEqualTo(code.status().value());
			assertThat(example.path("type").asString()).isEqualTo(code.type().toString());
		}
		assertThat(allowed("Problem", "code")).containsExactly(names(ErrorCode.values()));
	}

	@Test
	void aPurchaseShowsBothSuccessesItsErrorsAndItsUnits() {
		Endpoint purchase = endpoint("post", "/api/v1/meters/{meterId}/purchases");

		for (int success : new int[] { 200, 201 }) {
			assertThat(purchase.response(success).at("/content/application~1json/schema/$ref").asString())
				.endsWith("/PurchaseView");
		}
		assertThat(purchase.codes(422)).containsExactlyInAnyOrder("IDEMPOTENCY_KEY_REUSED",
				"INSUFFICIENT_WALLET_BALANCE", "METER_NOT_OPERATIONAL");
		assertThat(purchase.codes(409)).containsExactly("CONCURRENT_MODIFICATION");
		assertThat(purchase.spec().get("description").asString()).endsWith("Role: TENANT.");
		assertThat(schema("PurchaseRequest").at("/properties/amountKobo/example").asLong()).isEqualTo(200_000);
		assertThat(schema("PurchaseView").at("/properties/amountKobo/description").asString())
			.contains("divide by 100 for naira");
		assertThat(schema("PurchaseView").at("/properties/energyWh/description").asString())
			.contains("divide by 1000 for kWh");
	}

	@Test
	void creatingAnswers201AndSigningOut204() {
		assertThat(endpoint("post", "/api/v1/buildings").spec().get("responses").has("200")).isFalse();
		assertThat(endpoint("post", "/api/v1/buildings").response(201).isMissingNode()).isFalse();
		assertThat(endpoint("post", "/api/v1/units/{unitId}/invites").response(201).isMissingNode()).isFalse();
		assertThat(endpoint("post", "/api/v1/auth/logout").response(204).has("content")).isFalse();
	}

	@Test
	void aReportPeriodIsAMonth() {
		JsonNode period = endpoint("get", "/api/v1/reports/buildings/{buildingId}/revenue").spec()
			.get("parameters")
			.valueStream()
			.filter(parameter -> "period".equals(parameter.get("name").asString()))
			.findFirst()
			.orElseThrow();

		assertThat(period.at("/schema/type").asString()).isEqualTo("string");
		assertThat(schema("RevenueReportView").at("/properties/period/type").asString()).isEqualTo("string");
	}

	/** Written out in the views, which may not use another layer's enums, so they could fall behind. */
	@Test
	void documentedStatusesAndTypesMatchTheEnums() {
		assertThat(allowed("MeterView", "status")).containsExactly(names(MeterStatus.values()));
		assertThat(allowed("TenantMeterView", "status")).containsExactly(names(MeterStatus.values()));
		assertThat(allowed("MeterView", "gatewayType")).containsExactly(names(GatewayType.values()));
		assertThat(allowed("RegisterMeterRequest", "gatewayType")).containsExactly(names(GatewayType.values()));
		assertThat(allowed("ReplaceMeterRequest", "gatewayType")).containsExactly(names(GatewayType.values()));
		assertThat(allowed("TopUpView", "status")).containsExactly(names(PaymentStatus.values()));
		assertThat(allowed("PurchaseView", "status")).containsExactly(names(PurchaseStatus.values()));
		assertThat(allowed("TenancyView", "status")).containsExactly(names(TenancyStatus.values()));
		assertThat(allowed("AlertView", "status")).containsExactly(names(AlertStatus.values()));
		assertThat(allowed("AlertView", "type")).containsExactly(names(AlertType.values()));
		assertThat(allowed("AlertView", "severity")).containsExactly(names(AlertSeverity.values()));
	}

	private List<Endpoint> endpoints() {
		List<Endpoint> endpoints = new ArrayList<>();
		api.get("paths")
			.propertyStream()
			.forEach(path -> path.getValue()
				.propertyStream()
				.forEach(operation -> endpoints.add(new Endpoint(operation.getKey(), path.getKey(), operation.getValue()))));
		return endpoints;
	}

	private Endpoint endpoint(String method, String path) {
		return endpoints().stream()
			.filter(endpoint -> endpoint.method().equals(method) && endpoint.path().equals(path))
			.findFirst()
			.orElseThrow();
	}

	private JsonNode schema(String name) {
		return api.path("components").path("schemas").path(name);
	}

	private List<String> allowed(String schema, String property) {
		return schema(schema).path("properties").path(property).path("enum").valueStream().map(JsonNode::asString).toList();
	}

	private static String[] names(Enum<?>[] values) {
		return Arrays.stream(values).map(Enum::name).toArray(String[]::new);
	}

}
