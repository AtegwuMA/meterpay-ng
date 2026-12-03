package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.common.web.CorrelationIdFilter;
import com.theodomart.energy.telemetry.config.ReadingPartitionProperties;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps {@code meter_readings} partitioned ahead of time (M6-01): the current UTC month and the next
 * {@code monthsAhead} must each have a partition, because there is no default partition and a reading for a month
 * without one is refused.
 * <p>
 * Runs at startup and then on a fixed delay. Several instances may run it at once: the SQL function it calls takes an
 * advisory lock and skips partitions that exist, so each is created once.
 */
@Component
public class MeterReadingPartitionJob {

	private static final Logger log = LoggerFactory.getLogger(MeterReadingPartitionJob.class);

	private final JdbcTemplate jdbc;

	private final ReadingPartitionProperties properties;

	private final Clock clock;

	public MeterReadingPartitionJob(JdbcTemplate jdbc, ReadingPartitionProperties properties, Clock clock) {
		this.jdbc = jdbc;
		this.properties = properties;
		this.clock = clock;
	}

	/** Returns the months this run created a partition for, oldest first. */
	@Scheduled(initialDelay = 0, fixedDelayString = "${meterpay.telemetry.partitions.check-interval}")
	public List<YearMonth> ensurePartitions() {
		MDC.put(CorrelationIdFilter.MDC_KEY, "partitions-" + UUID.randomUUID());
		try {
			YearMonth current = YearMonth.now(clock.withZone(ZoneOffset.UTC));
			List<YearMonth> created = new ArrayList<>();
			for (int i = 0; i <= properties.monthsAhead(); i++) {
				YearMonth month = current.plusMonths(i);
				if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT ensure_meter_readings_partition(?)",
						Boolean.class, month.atDay(1)))) {
					created.add(month);
				}
			}
			if (!created.isEmpty()) {
				log.info("Meter reading partitions created: months={}", created);
			}
			return created;
		}
		finally {
			MDC.remove(CorrelationIdFilter.MDC_KEY);
		}
	}

}
