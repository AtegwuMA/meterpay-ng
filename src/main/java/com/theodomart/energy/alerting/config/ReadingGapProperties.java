package com.theodomart.energy.alerting.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The reading gap rule (M7-02). A meter in service with no reading for {@code threshold} gets a READING_GAP alert.
 * {@code checkInterval} is how often that is looked for, and is also read by the job's @Scheduled.
 */
@ConfigurationProperties("meterpay.alerting.reading-gap")
public record ReadingGapProperties(Duration threshold, Duration checkInterval) {

	public ReadingGapProperties {
		requirePositive(threshold, "threshold");
		requirePositive(checkInterval, "check-interval");
	}

	private static void requirePositive(Duration value, String name) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalStateException("meterpay.alerting.reading-gap." + name + " must be positive");
		}
	}

}
