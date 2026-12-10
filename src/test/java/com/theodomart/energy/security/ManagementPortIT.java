package com.theodomart.energy.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;

/**
 * Real ports, because MockMvc has only one (DESIGN 17.20). Random ones stand in for 8080, which Nginx proxies, and 8081,
 * which nothing outside may reach. Tests switch metric exports off, so the Prometheus one is switched back on.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = "management.prometheus.metrics.export.enabled=true")
class ManagementPortIT extends IntegrationTest {

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int publicPort;

	@LocalManagementPort
	private int managementPort;

	@Autowired
	private Environment environment;

	@Test
	void thePublicPortServesNoActuatorEndpoint() throws Exception {
		for (String path : new String[] { "", "/prometheus", "/health", "/health/readiness", "/info", "/env" }) {
			HttpResponse<String> response = get(publicPort, "/actuator" + path);

			assertThat(response.statusCode()).as("/actuator" + path).isEqualTo(404);
			assertThat(response.body()).doesNotContain("meterpay_", "UP");
		}
	}

	@Test
	void theManagementPortServesEveryBusinessMetricWithoutAToken() throws Exception {
		HttpResponse<String> response = get(managementPort, "/actuator/prometheus");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("meterpay_payments_paid_total", "meterpay_vends_total",
				"meterpay_readings_ingested_total{outcome=\"stored\"}", "meterpay_readings_lag_seconds_count",
				"meterpay_ledger_imbalance_kobo", "meterpay_ledger_accounts_mismatched");
	}

	@Test
	void theManagementPortServesNothingElse() throws Exception {
		assertThat(get(managementPort, "/actuator/env").statusCode()).isNotEqualTo(200);
		assertThat(get(managementPort, "/api/v1/me").statusCode()).isNotEqualTo(200);
		assertThat(get(managementPort, "/v3/api-docs").statusCode()).isEqualTo(404);
		assertThat(environment.getProperty("management.server.address")).isEqualTo("127.0.0.1");
	}

	@Test
	void healthCoversEveryDependencyButOnlyTheDatabaseDecidesReadiness() throws Exception {
		HttpResponse<String> health = get(managementPort, "/actuator/health");
		HttpResponse<String> readiness = get(managementPort, "/actuator/health/readiness");
		HttpResponse<String> liveness = get(managementPort, "/actuator/health/liveness");

		assertThat(health.statusCode()).isEqualTo(200);
		assertThat(components(health)).containsKeys("db", "redis", "kafka");
		assertThat(JsonPath.<String>read(health.body(), "$.components.kafka.status")).isEqualTo("UP");
		assertThat(readiness.statusCode()).isEqualTo(200);
		assertThat(components(readiness)).containsOnlyKeys("db", "readinessState");
		assertThat(liveness.statusCode()).isEqualTo(200);
		assertThat(components(liveness)).containsOnlyKeys("livenessState");
	}

	private static Map<String, Object> components(HttpResponse<String> response) {
		return JsonPath.read(response.body(), "$.components");
	}

	private HttpResponse<String> get(int port, String path) throws IOException, InterruptedException {
		return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
				HttpResponse.BodyHandlers.ofString());
	}

}
