package com.theodomart.energy.telemetry.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settling a meter at tenancy end (DESIGN 17.10). With no final reading within {@code timeout} of the end, the meter
 * is settled on its last known reading. {@code checkInterval} is how often that is looked for, and is also read by
 * the job's @Scheduled.
 */
@ConfigurationProperties("meterpay.telemetry.settlement")
public record SettlementProperties(Duration timeout, Duration checkInterval) {

	public SettlementProperties {
		requirePositive(timeout, "timeout");
		requirePositive(checkInterval, "check-interval");
	}

	private static void requirePositive(Duration value, String name) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalStateException("meterpay.telemetry.settlement." + name + " must be positive");
		}
	}

}
