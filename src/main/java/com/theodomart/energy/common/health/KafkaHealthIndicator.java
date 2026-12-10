package com.theodomart.energy.common.health;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

/**
 * Spring Boot has no health check for Kafka. This one shows an outage on {@code /actuator/health} but is not part of
 * readiness: without Kafka the API still works, and its events wait in the outbox (DESIGN 17.20).
 */
@Component
class KafkaHealthIndicator extends AbstractHealthIndicator {

	private static final int TIMEOUT_MILLIS = 2_000;

	private final KafkaAdmin kafka;

	KafkaHealthIndicator(KafkaAdmin kafka) {
		super("Kafka health check failed");
		this.kafka = kafka;
	}

	@Override
	protected void doHealthCheck(Health.Builder builder) throws Exception {
		// A client per check: one kept open would log a failed reconnect every second of an outage.
		AdminClient admin = AdminClient.create(kafka.getConfigurationProperties());
		try {
			String clusterId = admin.describeCluster(new DescribeClusterOptions().timeoutMs(TIMEOUT_MILLIS))
				.clusterId()
				.get(2L * TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
			builder.up().withDetail("clusterId", clusterId);
		}
		finally {
			admin.close(Duration.ZERO);
		}
	}

}
