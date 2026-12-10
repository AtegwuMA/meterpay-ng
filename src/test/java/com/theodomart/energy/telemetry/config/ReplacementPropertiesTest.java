package com.theodomart.energy.telemetry.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ReplacementPropertiesTest {

	@Test
	void theDefaultIsValid() {
		assertThat(new ReplacementProperties(Duration.ofHours(1)).gapThreshold()).isEqualTo(Duration.ofHours(1));
	}

	@Test
	void nonsenseIsRefusedAtStartup() {
		for (Duration bad : new Duration[] { null, Duration.ZERO, Duration.ofMinutes(-1) }) {
			assertThatThrownBy(() -> new ReplacementProperties(bad)).hasMessageContaining("gap-threshold");
		}
	}

}
