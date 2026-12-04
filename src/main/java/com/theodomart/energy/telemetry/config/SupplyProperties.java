package com.theodomart.energy.telemetry.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How a failed relay command after a cutoff is retried (M6-05): exponential backoff from {@code initialInterval},
 * never waiting longer than {@code maxInterval}, at most {@code maxRetries} times after the first attempt.
 */
@ConfigurationProperties("meterpay.telemetry.supply")
public record SupplyProperties(Duration initialInterval, int multiplier, Duration maxInterval, int maxRetries) {

	public SupplyProperties {
		requirePositive(initialInterval, "initial-interval");
		requirePositive(maxInterval, "max-interval");
		if (maxInterval.compareTo(initialInterval) < 0) {
			throw new IllegalStateException(
					"meterpay.telemetry.supply.max-interval must not be shorter than initial-interval");
		}
		if (multiplier < 1) {
			throw new IllegalStateException("meterpay.telemetry.supply.multiplier must be a whole number of at least 1");
		}
		if (maxRetries < 0) {
			throw new IllegalStateException("meterpay.telemetry.supply.max-retries must not be negative");
		}
	}

	private static void requirePositive(Duration value, String name) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalStateException("meterpay.telemetry.supply." + name + " must be positive");
		}
	}

}
