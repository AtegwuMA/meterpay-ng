package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.repository.MeterReadingRepository;
import com.theodomart.energy.telemetry.service.ReadingHistoryService;
import com.theodomart.energy.telemetry.service.ReadingHistoryView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ReadingHistoryServiceImpl implements ReadingHistoryService {

	/** At one reading a minute, 31 days is about 44,600 rows: the most one response carries (DESIGN 9). */
	static final Duration MAX_RANGE = Duration.ofDays(31);

	static final Duration DEFAULT_RANGE = Duration.ofDays(1);

	private final MeterService meters;

	private final MeterReadingRepository readings;

	private final Clock clock;

	public ReadingHistoryServiceImpl(MeterService meters, MeterReadingRepository readings, Clock clock) {
		this.meters = meters;
		this.readings = readings;
		this.clock = clock;
	}

	@Override
	public ReadingHistoryView history(CurrentUser user, UUID meterId, Instant from, Instant to) {
		// Access first, so a stranger gets the same 404 whatever range they ask for.
		meters.get(user, meterId);
		Instant end = to != null ? to : clock.instant();
		Instant start = from != null ? from : end.minus(DEFAULT_RANGE);
		if (!start.isBefore(end)) {
			throw new InvalidRequestException("from must be before to.");
		}
		if (Duration.between(start, end).compareTo(MAX_RANGE) > 0) {
			throw new InvalidRequestException("The range from from to to must be at most 31 days.");
		}
		return new ReadingHistoryView(meterId, start, end, readings.findBetween(meterId, start, end));
	}

}
