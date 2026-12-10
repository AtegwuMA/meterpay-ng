package com.theodomart.energy.common.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.kafka.core.KafkaAdmin;

/** That a running Kafka is UP is covered by ManagementPortIT. */
class KafkaHealthIndicatorTest {

	@Test
	void anUnreachableBrokerIsReportedDownWithinSeconds() {
		KafkaHealthIndicator kafka = new KafkaHealthIndicator(
				new KafkaAdmin(Map.of("bootstrap.servers", "localhost:1")));

		Health health = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> kafka.health());

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
	}

}
