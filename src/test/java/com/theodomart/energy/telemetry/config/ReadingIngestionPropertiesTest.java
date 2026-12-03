package com.theodomart.energy.telemetry.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ReadingIngestionPropertiesTest {

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new ReadingIngestionProperties(Duration.ZERO, 3, Duration.ofMinutes(5)))
			.hasMessageContaining("retry-interval");
		assertThatThrownBy(() -> new ReadingIngestionProperties(Duration.ofSeconds(1), -1, Duration.ofMinutes(5)))
			.hasMessageContaining("max-retries");
		assertThatThrownBy(() -> new ReadingIngestionProperties(Duration.ofSeconds(1), 3, null))
			.hasMessageContaining("max-clock-skew");
	}

}
