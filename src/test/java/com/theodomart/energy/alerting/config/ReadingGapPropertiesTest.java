package com.theodomart.energy.alerting.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ReadingGapPropertiesTest {

	@Test
	void theDefaultsAreValid() {
		assertThat(new ReadingGapProperties(Duration.ofHours(6), Duration.ofMinutes(15)).threshold())
			.isEqualTo(Duration.ofHours(6));
	}

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new ReadingGapProperties(Duration.ofHours(-1), Duration.ofMinutes(15)))
			.hasMessageContaining("threshold");
		assertThatThrownBy(() -> new ReadingGapProperties(Duration.ofHours(6), Duration.ZERO))
			.hasMessageContaining("check-interval");
	}

}
