package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.telemetry.config.ReadingIngestionProperties;
import com.theodomart.energy.telemetry.repository.MeterReadingRepository;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import com.theodomart.energy.telemetry.service.SettlementService;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class ReadingIngestionServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-03T19:00:00Z");

	private final MeterReadingRepository readings = mock();

	private final MeterService meters = mock();

	private final MeterCreditService credits = mock();

	private final SettlementService settlements = mock();

	private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

	private final ReadingIngestionServiceImpl service = new ReadingIngestionServiceImpl(readings, meters, credits,
			settlements,
			new ReadingIngestionProperties(Duration.ofSeconds(1), 3, Duration.ofMinutes(5)),
			Clock.fixed(NOW, ZoneOffset.UTC), registry);

	private final UUID meter = UUID.randomUUID();

	@Test
	void theNewestReadingIsStoredAndItsLagMeasured() {
		MeterReading reading = reading(NOW.minusSeconds(4));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);
		when(meters.recordReading(meter, 52_000, true, reading.readAt())).thenReturn(Energy.ZERO);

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
		verifyNoInteractions(meters, credits, settlements);
	}

	@Test
	void consumptionIsDeductedThenTheThresholdsChecked() {
		MeterReading reading = reading(NOW.minusSeconds(4));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);
		when(meters.recordReading(meter, 52_000, true, reading.readAt())).thenReturn(Energy.ofWh(140));

		service.ingest(reading);

		InOrder order = inOrder(meters, credits);
		order.verify(meters).recordReading(meter, 52_000, true, reading.readAt());
		order.verify(credits)
			.apply(new CreditChangeCommand(meter, CreditEntryType.CONSUMPTION, Energy.ofWh(-140),
					ReadingIngestionServiceImpl.referenceFor(reading)));
		order.verify(meters).checkCreditThresholds(meter, Energy.ofWh(140));
		verify(settlements).settleIfFinal(reading);
	}

	@Test
	void aBaselineOrAReadingWithNothingToBillRecordsNoCreditChange() {
		MeterReading reading = reading(NOW.minusSeconds(4));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);
		when(meters.recordReading(meter, 52_000, true, reading.readAt())).thenReturn(Energy.ZERO);

		service.ingest(reading);

		verifyNoInteractions(credits);
		verify(meters).checkCreditThresholds(meter, Energy.ZERO);
	}

	@Test
	void aReadingAlwaysGivesTheSameCreditReferenceAndDifferentReadingsDifferentOnes() {
		MeterReading reading = reading(NOW);

		assertThat(ReadingIngestionServiceImpl.referenceFor(reading))
			.isEqualTo(ReadingIngestionServiceImpl.referenceFor(reading(NOW)))
			.isNotEqualTo(ReadingIngestionServiceImpl.referenceFor(reading(NOW.plusNanos(1_000))))
			.isNotEqualTo(ReadingIngestionServiceImpl.referenceFor(
					new MeterReading(UUID.randomUUID(), 52_000, 2_300, 600, true, NOW)));
	}

	@Test
	void aRepeatIsADuplicateAndNotAskedAboutAgain() {
		MeterReading reading = reading(NOW.minusSeconds(4));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(false);

		assertThat(service.ingest(reading)).isEqualTo(IngestOutcome.DUPLICATE);
		verify(readings, never()).hasReadingAfter(any(), any());
		verifyNoInteractions(meters, credits, settlements);
		assertThat(counted("duplicate")).isEqualTo(1);
	}

	@Test
	void aMeterClockSlightlyAheadIsAccepted() {
		MeterReading reading = reading(NOW.plus(Duration.ofMinutes(5)));
		when(readings.insertIfAbsent(reading, NOW)).thenReturn(true);
		when(meters.recordReading(meter, 52_000, true, reading.readAt())).thenReturn(Energy.ZERO);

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
