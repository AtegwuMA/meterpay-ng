package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.repository.MeterReadingRepository;
import com.theodomart.energy.telemetry.service.MeterReadingView;
import com.theodomart.energy.telemetry.service.ReadingHistoryView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReadingHistoryServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");

	private final MeterService meters = mock();

	private final MeterReadingRepository readings = mock();

	private final ReadingHistoryServiceImpl service = new ReadingHistoryServiceImpl(meters, readings,
			Clock.fixed(NOW, ZoneOffset.UTC));

	private final CurrentUser user = new CurrentUser(UUID.randomUUID(), Role.LANDLORD);

	private final UUID meter = UUID.randomUUID();

	private final List<MeterReadingView> stored = List
		.of(new MeterReadingView(NOW.minusSeconds(60), 52_000, 2_300, 450, true));

	@Test
	void theLastDayIsTheDefault() {
		when(readings.findBetween(meter, NOW.minus(Duration.ofDays(1)), NOW)).thenReturn(stored);

		ReadingHistoryView history = service.history(user, meter, null, null);

		assertThat(history).isEqualTo(new ReadingHistoryView(meter, NOW.minus(Duration.ofDays(1)), NOW, stored));
	}

	@Test
	void aMissingBoundIsFilledFromTheOther() {
		Instant to = NOW.minus(Duration.ofDays(3));
		assertThat(service.history(user, meter, null, to).from()).isEqualTo(to.minus(Duration.ofDays(1)));

		Instant from = NOW.minus(Duration.ofDays(10));
		assertThat(service.history(user, meter, from, null).to()).isEqualTo(NOW);
	}

	@Test
	void exactly31DaysIsAllowedAndMoreIsRefused() {
		Instant to = NOW;
		assertThat(service.history(user, meter, to.minus(Duration.ofDays(31)), to).meterId()).isEqualTo(meter);

		assertThatThrownBy(() -> service.history(user, meter, to.minus(Duration.ofDays(31)).minusSeconds(1), to))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("31 days");
	}

	@Test
	void fromMustBeBeforeTo() {
		assertThatThrownBy(() -> service.history(user, meter, NOW, NOW)).isInstanceOf(InvalidRequestException.class);
		assertThatThrownBy(() -> service.history(user, meter, NOW.plusSeconds(1), null))
			.isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void someoneWhoMayNotSeeTheMeterGetsNotFoundWhateverTheRange() {
		when(meters.get(user, meter)).thenThrow(new ResourceNotFoundException("Meter was not found."));

		assertThatThrownBy(() -> service.history(user, meter, NOW, NOW.minusSeconds(1)))
			.isInstanceOf(ResourceNotFoundException.class);
		verifyNoInteractions(readings);
	}

}
