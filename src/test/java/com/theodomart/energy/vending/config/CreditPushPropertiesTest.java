package com.theodomart.energy.vending.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class CreditPushPropertiesTest {

	@Test
	void theDefaultsAreValidAndBuildAnErrorHandler() {
		CreditPushProperties properties = new CreditPushProperties(Duration.ofSeconds(1), 2, Duration.ofSeconds(60),
				8);

		assertThat(VendingConfig.creditPushErrorHandler(properties)).isNotNull();
	}

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new CreditPushProperties(Duration.ZERO, 2, Duration.ofSeconds(60), 8))
			.hasMessageContaining("initial-interval");
		assertThatThrownBy(() -> new CreditPushProperties(Duration.ofSeconds(10), 2, Duration.ofSeconds(5), 8))
			.hasMessageContaining("max-interval");
		assertThatThrownBy(() -> new CreditPushProperties(Duration.ofSeconds(1), 0, Duration.ofSeconds(60), 8))
			.hasMessageContaining("multiplier");
		assertThatThrownBy(() -> new CreditPushProperties(Duration.ofSeconds(1), 2, Duration.ofSeconds(60), -1))
			.hasMessageContaining("max-retries");
	}

}
