package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.telemetry.config.ReadingIngestionProperties;
import com.theodomart.energy.telemetry.repository.MeterReadingRepository;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReadingIngestionServiceImpl implements ReadingIngestionService {

	static final String INGESTED_COUNTER = "meterpay.readings.ingested";

	static final String LAG_TIMER = "meterpay.readings.lag";

	private static final Logger log = LoggerFactory.getLogger(ReadingIngestionServiceImpl.class);

	private final MeterReadingRepository readings;

	private final ReadingIngestionProperties properties;

	private final Clock clock;

	private final Map<IngestOutcome, Counter> ingested = new EnumMap<>(IngestOutcome.class);

	private final Timer lag;

	public ReadingIngestionServiceImpl(MeterReadingRepository readings, ReadingIngestionProperties properties,
			Clock clock, MeterRegistry registry) {
		this.readings = readings;
		this.properties = properties;
		this.clock = clock;
		for (IngestOutcome outcome : IngestOutcome.values()) {
			ingested.put(outcome, Counter.builder(INGESTED_COUNTER)
				.description("Meter readings received, by what happened to them")
				.tag("outcome", outcome.name().toLowerCase())
				.register(registry));
		}
		this.lag = Timer.builder(LAG_TIMER)
			.description("From when a meter took a reading to when it was stored")
			.register(registry);
	}

	@Override
	@Transactional
	public IngestOutcome ingest(MeterReading reading) {
		Instant receivedAt = clock.instant();
		requireValid(reading, receivedAt);
		IngestOutcome outcome;
		if (!readings.insertIfAbsent(reading, receivedAt)) {
			outcome = IngestOutcome.DUPLICATE;
		}
		else if (readings.hasReadingAfter(reading.meterId(), reading.readAt())) {
			// DESIGN 8.3 step 3: kept as history, but consumption is only ever measured from the newest reading.
			outcome = IngestOutcome.LATE;
		}
		else {
			outcome = IngestOutcome.STORED;
		}
		ingested.get(outcome).increment();
		if (outcome != IngestOutcome.DUPLICATE && !reading.readAt().isAfter(receivedAt)) {
			lag.record(Duration.between(reading.readAt(), receivedAt));
		}
		log.debug("Reading ingested: meterId={} readAt={} outcome={}", reading.meterId(), reading.readAt(), outcome);
		return outcome;
	}

	private void requireValid(MeterReading reading, Instant now) {
		if (reading == null || reading.meterId() == null || reading.readAt() == null) {
			throw new IllegalArgumentException("A reading needs a meter id and a time");
		}
		if (reading.registerWh() < 0) {
			throw new IllegalArgumentException("A register cannot be negative: " + reading.registerWh() + " Wh");
		}
		// A meter whose clock runs far ahead would otherwise become the newest reading for months, and every true
		// reading after it would look late and never be deducted.
		if (reading.readAt().isAfter(now.plus(properties.maxClockSkew()))) {
			throw new IllegalArgumentException("Reading dated in the future: readAt=" + reading.readAt());
		}
	}

}
