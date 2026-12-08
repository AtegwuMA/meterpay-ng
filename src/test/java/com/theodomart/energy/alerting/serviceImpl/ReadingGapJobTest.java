package com.theodomart.energy.alerting.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.alerting.config.ReadingGapProperties;
import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.SilentMeterView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class ReadingGapJobTest {

	private static final Instant NOW = Instant.parse("2026-12-08T12:00:00Z");

	private final MeterService meters = mock();

	private final AlertService alerts = mock();

	private final ReadingGapJob job = new ReadingGapJob(meters, alerts,
			new ReadingGapProperties(Duration.ofHours(6), Duration.ofMinutes(15)), JsonMapper.builder().build(),
			Clock.fixed(NOW, ZoneOffset.UTC));

	private final SilentMeterView silent = new SilentMeterView(UUID.randomUUID(), UUID.randomUUID(),
			NOW.minus(Duration.ofHours(7)));

	@Test
	void aMeterSilentPastTheThresholdRaisesAReadingGapKeyedByItsLastReading() {
		when(meters.silentSince(NOW.minus(Duration.ofHours(6)))).thenReturn(List.of(silent));
		when(alerts.raise(any())).thenReturn(true);

		assertThat(job.raiseForSilentMeters()).isEqualTo(1);

		ArgumentCaptor<RaiseAlertCommand> raised = ArgumentCaptor.forClass(RaiseAlertCommand.class);
		verify(alerts).raise(raised.capture());
		assertThat(raised.getValue().type()).isEqualTo("READING_GAP");
		assertThat(raised.getValue().meterId()).isEqualTo(silent.meterId());
		assertThat(raised.getValue().raisedAt()).isEqualTo(NOW);
		assertThat(raised.getValue().sourceEventId()).isEqualTo(ReadingGapJob.keyOf(silent));
		assertThat(raised.getValue().details()).contains("\"lastReadingAt\":\"" + silent.lastReadingAt() + "\"")
			.contains("\"thresholdSeconds\":21600");
	}

	@Test
	void oneSilenceIsOneKeyAndANewSilenceIsAnother() {
		SilentMeterView later = new SilentMeterView(silent.meterId(), silent.unitId(),
				silent.lastReadingAt().plusSeconds(60));

		assertThat(ReadingGapJob.keyOf(silent))
			.isEqualTo(ReadingGapJob.keyOf(new SilentMeterView(silent.meterId(), null, silent.lastReadingAt())))
			.isNotEqualTo(ReadingGapJob.keyOf(later));
	}

	@Test
	void anAlertAlreadyRaisedIsNotCountedAndOneFailureDoesNotStopTheRest() {
		SilentMeterView broken = new SilentMeterView(UUID.randomUUID(), null, NOW.minus(Duration.ofDays(2)));
		when(meters.silentSince(any())).thenReturn(List.of(broken, silent));
		when(alerts.raise(argThat(c -> c != null && c.meterId().equals(broken.meterId()))))
			.thenThrow(new IllegalStateException("database away"));
		when(alerts.raise(argThat(c -> c != null && c.meterId().equals(silent.meterId())))).thenReturn(false);

		assertThat(job.raiseForSilentMeters()).isZero();

		verify(alerts).raise(argThat(c -> c != null && c.meterId().equals(silent.meterId())));
	}

}
