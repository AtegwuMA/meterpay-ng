package com.theodomart.energy.telemetry.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How readings are ingested (M6-03, DESIGN 8.3).
 *
 * @param retryInterval the wait between attempts at a reading that failed for a reason a retry may fix
 * @param maxRetries attempts after the first before the reading goes to the DLT
 * @param maxClockSkew how far ahead of our clock a meter's clock may run before its reading is refused
 */
@ConfigurationProperties("meterpay.telemetry.ingestion")
public record ReadingIngestionProperties(Duration retryInterval, int maxRetries, Duration maxClockSkew) {

	public ReadingIngestionProperties {
		requirePositive(retryInterval, "retry-interval");
		requirePositive(maxClockSkew, "max-clock-skew");
		if (maxRetries < 0) {
			throw new IllegalStateException("meterpay.telemetry.ingestion.max-retries must not be negative");
		}
	}

	private static void requirePositive(Duration value, String name) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalStateException("meterpay.telemetry.ingestion." + name + " must be positive");
		}
	}

}
