package com.theodomart.energy.telemetry.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class SupplyPropertiesTest {

	@Test
	void theDefaultsAreValidAndBuildAnErrorHandler() {
		SupplyProperties properties = new SupplyProperties(Duration.ofSeconds(1), 2, Duration.ofSeconds(60), 8);

		assertThat(TelemetryConfig.supplyErrorHandler(properties)).isNotNull();
	}

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new SupplyProperties(null, 2, Duration.ofSeconds(60), 8))
			.hasMessageContaining("initial-interval");
		assertThatThrownBy(() -> new SupplyProperties(Duration.ofSeconds(10), 2, Duration.ofSeconds(5), 8))
			.hasMessageContaining("max-interval");
		assertThatThrownBy(() -> new SupplyProperties(Duration.ofSeconds(1), 0, Duration.ofSeconds(60), 8))
			.hasMessageContaining("multiplier");
		assertThatThrownBy(() -> new SupplyProperties(Duration.ofSeconds(1), 2, Duration.ofSeconds(60), -1))
			.hasMessageContaining("max-retries");
	}

}
