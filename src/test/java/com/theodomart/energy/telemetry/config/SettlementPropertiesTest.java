package com.theodomart.energy.telemetry.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class SettlementPropertiesTest {

	@Test
	void theDefaultsAreValid() {
		assertThat(new SettlementProperties(Duration.ofHours(6), Duration.ofMinutes(5)).timeout())
			.isEqualTo(Duration.ofHours(6));
	}

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new SettlementProperties(Duration.ZERO, Duration.ofMinutes(5)))
			.hasMessageContaining("timeout");
		assertThatThrownBy(() -> new SettlementProperties(Duration.ofHours(6), null))
			.hasMessageContaining("check-interval");
	}

}
