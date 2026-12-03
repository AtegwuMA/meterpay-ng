package com.theodomart.energy.telemetry.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ReadingPartitionPropertiesTest {

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new ReadingPartitionProperties(Duration.ZERO, 3))
			.hasMessageContaining("check-interval");
		assertThatThrownBy(() -> new ReadingPartitionProperties(null, 3)).hasMessageContaining("check-interval");
		assertThatThrownBy(() -> new ReadingPartitionProperties(Duration.ofHours(12), 0))
			.hasMessageContaining("months-ahead");
	}

}
