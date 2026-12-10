package com.theodomart.energy.telemetry.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Replacing a meter (DESIGN 17.1, M7-07). A replaced meter whose newest reading is older than {@code gapThreshold} is
 * taken to have died: whatever was used since is not billed, and the landlord gets an alert saying so.
 */
@ConfigurationProperties("meterpay.telemetry.replacement")
public record ReplacementProperties(Duration gapThreshold) {

	public ReplacementProperties {
		if (gapThreshold == null || gapThreshold.isZero() || gapThreshold.isNegative()) {
			throw new IllegalStateException("meterpay.telemetry.replacement.gap-threshold must be positive");
		}
	}

}
