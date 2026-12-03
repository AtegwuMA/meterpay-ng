package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.telemetry.config.ReadingPartitionProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class MeterReadingPartitionJobTest {

	private static final String SQL = "SELECT ensure_meter_readings_partition(?)";

	private final JdbcTemplate jdbc = mock();

	private MeterReadingPartitionJob jobAt(String instant, String zone) {
		return new MeterReadingPartitionJob(jdbc, new ReadingPartitionProperties(Duration.ofHours(12), 3),
				Clock.fixed(Instant.parse(instant), ZoneId.of(zone)));
	}

	@Test
	void theCurrentMonthAndTheNextThreeAreEnsuredAcrossTheYearEnd() {
		when(jdbc.queryForObject(eq(SQL), eq(Boolean.class), any(Object[].class))).thenReturn(false);

		jobAt("2026-12-15T10:00:00Z", "UTC").ensurePartitions();

		ArgumentCaptor<Object> months = ArgumentCaptor.forClass(Object.class);
		verify(jdbc, times(4)).queryForObject(eq(SQL), eq(Boolean.class), months.capture());
		assertThat(months.getAllValues()).containsExactly(LocalDate.of(2026, 12, 1), LocalDate.of(2027, 1, 1),
				LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1));
	}

	@Test
	void monthsAreUtcWhateverTheServersZone() {
		when(jdbc.queryForObject(eq(SQL), eq(Boolean.class), any(Object[].class))).thenReturn(false);

		// 00:30 on 1 January in Lagos is still December in UTC, and the partitions are UTC months.
		jobAt("2026-12-31T23:30:00Z", "Africa/Lagos").ensurePartitions();

		verify(jdbc).queryForObject(SQL, Boolean.class, LocalDate.of(2026, 12, 1));
	}

	@Test
	void onlyTheMonthsActuallyCreatedAreReported() {
		when(jdbc.queryForObject(eq(SQL), eq(Boolean.class), any(Object[].class))).thenReturn(false);
		when(jdbc.queryForObject(SQL, Boolean.class, LocalDate.of(2027, 3, 1))).thenReturn(true);

		assertThat(jobAt("2026-12-15T10:00:00Z", "UTC").ensurePartitions()).containsExactly(YearMonth.of(2027, 3));
	}

}
