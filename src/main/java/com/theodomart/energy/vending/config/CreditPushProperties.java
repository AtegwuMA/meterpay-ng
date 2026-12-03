package com.theodomart.energy.vending.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How a failed credit push is retried (DESIGN 8.2 step 5): exponential backoff from {@code initialInterval}, never
 * waiting longer than {@code maxInterval}, at most {@code maxRetries} times after the first attempt.
 */
@ConfigurationProperties("meterpay.vending.credit-push")
public record CreditPushProperties(Duration initialInterval, int multiplier, Duration maxInterval, int maxRetries) {

	public CreditPushProperties {
		requirePositive(initialInterval, "initial-interval");
		requirePositive(maxInterval, "max-interval");
		if (maxInterval.compareTo(initialInterval) < 0) {
			throw new IllegalStateException(
					"meterpay.vending.credit-push.max-interval must not be shorter than initial-interval");
		}
		if (multiplier < 1) {
			throw new IllegalStateException("meterpay.vending.credit-push.multiplier must be a whole number of at least 1");
		}
		if (maxRetries < 0) {
			throw new IllegalStateException("meterpay.vending.credit-push.max-retries must not be negative");
		}
	}

	private static void requirePositive(Duration value, String name) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalStateException("meterpay.vending.credit-push." + name + " must be positive");
		}
	}

}
