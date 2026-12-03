package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.telemetry.config.ReadingIngestionProperties;
import com.theodomart.energy.telemetry.repository.MeterReadingRepository;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ReadingIngestionServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-03T19:00:00Z");

	private final MeterReadingRepository readings = mock();

	private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

	private final ReadingIngestionServiceImpl service = new ReadingIngestionServiceImpl(readings,
			new ReadingIngestionProperties(Duration.ofSeconds(1), 3, Duration.ofMinutes(5)),
			Clock.fixed(NOW, ZoneOffset.UTC), registry);

	private final UUID meter = UUID.randomUUID();

	@Test
	void theNewestReadingIsStoredAndItsLagMeasured() {
		MeterReading reading = reading(NOW.minusSeconds(4));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);

		assertThat(service.ingest(reading)).isEqualTo(IngestOutcome.STORED);
		assertThat(counted("stored")).isEqualTo(1);
		assertThat(registry.get(ReadingIngestionServiceImpl.LAG_TIMER).timer().totalTime(TimeUnit.SECONDS))
			.isEqualTo(4);
	}

	@Test
	void aReadingOlderThanOneAlreadyStoredIsKeptButLate() {
		MeterReading reading = reading(NOW.minusSeconds(120));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);
		when(readings.hasReadingAfter(meter, reading.readAt())).thenReturn(true);

		assertThat(service.ingest(reading)).isEqualTo(IngestOutcome.LATE);
		assertThat(counted("late")).isEqualTo(1);
	}

	@Test
	void aRepeatIsADuplicateAndNotAskedAboutAgain() {
		MeterReading reading = reading(NOW.minusSeconds(4));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(false);

		assertThat(service.ingest(reading)).isEqualTo(IngestOutcome.DUPLICATE);
		verify(readings, never()).hasReadingAfter(any(), any());
		assertThat(counted("duplicate")).isEqualTo(1);
	}

	@Test
	void aMeterClockSlightlyAheadIsAccepted() {
		MeterReading reading = reading(NOW.plus(Duration.ofMinutes(5)));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);

		assertThat(service.ingest(reading)).isEqualTo(IngestOutcome.STORED);
	}

	@Test
	void invalidReadingsAreRefusedBeforeTheDatabase() {
		assertThatThrownBy(() -> service.ingest(reading(NOW.plus(Duration.ofMinutes(6)))))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("future");
		assertThatThrownBy(() -> service.ingest(new MeterReading(meter, -1, null, null, true, NOW)))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> service.ingest(new MeterReading(null, 1, null, null, true, NOW)))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> service.ingest(new MeterReading(meter, 1, null, null, true, null)))
			.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(readings);
	}

	private MeterReading reading(Instant readAt) {
		return new MeterReading(meter, 52_000, 2_300, 600, true, readAt);
	}

	private double counted(String outcome) {
		return registry.get(ReadingIngestionServiceImpl.INGESTED_COUNTER).tag("outcome", outcome).counter().count();
	}

}
