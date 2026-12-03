package com.theodomart.energy.telemetry.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How far ahead {@code meter_readings} partitions are kept (M6-01). The check interval is also read by @Scheduled
 * from the same prefix.
 *
 * @param checkInterval how often the job looks for missing partitions
 * @param monthsAhead how many months after the current one must already have a partition
 */
@ConfigurationProperties("meterpay.telemetry.partitions")
public record ReadingPartitionProperties(Duration checkInterval, int monthsAhead) {

	public ReadingPartitionProperties {
		if (checkInterval == null || checkInterval.isZero() || checkInterval.isNegative()) {
			throw new IllegalStateException("meterpay.telemetry.partitions.check-interval must be positive");
		}
		// At least one month ahead, or readings stop at midnight UTC on the first of the month until the next check.
		if (monthsAhead < 1) {
			throw new IllegalStateException("meterpay.telemetry.partitions.months-ahead must be at least 1");
		}
	}

}
