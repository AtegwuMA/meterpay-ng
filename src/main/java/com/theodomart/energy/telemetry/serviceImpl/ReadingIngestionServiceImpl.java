package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.tx.AfterCommit;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.telemetry.config.ReadingIngestionProperties;
import com.theodomart.energy.telemetry.repository.MeterReadingRepository;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import com.theodomart.energy.telemetry.service.SettlementService;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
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

	private final MeterService meters;

	private final MeterCreditService credits;

	private final SettlementService settlements;

	private final ReadingIngestionProperties properties;

	private final Clock clock;

	private final Map<IngestOutcome, Counter> ingested = new EnumMap<>(IngestOutcome.class);

	private final Timer lag;

	public ReadingIngestionServiceImpl(MeterReadingRepository readings, MeterService meters,
			MeterCreditService credits, SettlementService settlements, ReadingIngestionProperties properties, Clock clock,
			MeterRegistry registry) {
		this.readings = readings;
		this.meters = meters;
		this.credits = credits;
		this.settlements = settlements;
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
		IngestOutcome outcome = store(reading, receivedAt);
		// A lost optimistic lock at commit sends the reading through here again, and it must count once.
		AfterCommit.run(() -> count(outcome, reading.readAt(), receivedAt));
		log.debug("Reading ingested: meterId={} readAt={} outcome={}", reading.meterId(), reading.readAt(), outcome);
		return outcome;
	}

	private void count(IngestOutcome outcome, Instant readAt, Instant receivedAt) {
		ingested.get(outcome).increment();
		if (outcome != IngestOutcome.DUPLICATE && !readAt.isAfter(receivedAt)) {
			lag.record(Duration.between(readAt, receivedAt));
		}
	}

	private IngestOutcome store(MeterReading reading, Instant receivedAt) {
		if (!readings.insertIfAbsent(reading, receivedAt)) {
			return IngestOutcome.DUPLICATE;
		}
		if (readings.hasReadingAfter(reading.meterId(), reading.readAt())) {
			// DESIGN 8.3 step 3: kept as history, but consumption is only ever measured from the newest reading.
			return IngestOutcome.LATE;
		}
		deductConsumption(reading);
		return IngestOutcome.STORED;
	}

	/**
	 * DESIGN 8.3 steps 4 to 6, in the transaction that stored the reading, so a reading is stored and billed together
	 * or not at all. A purchase changing the meter at the same moment fails this with an optimistic lock error, and
	 * the listener's retry runs the whole reading again.
	 */
	private void deductConsumption(MeterReading reading) {
		Energy consumed = meters.recordReading(reading.meterId(), reading.registerWh(), reading.relayClosed(),
				reading.readAt());
		if (consumed.isPositive()) {
			credits.apply(new CreditChangeCommand(reading.meterId(), CreditEntryType.CONSUMPTION,
					Energy.ZERO.subtract(consumed), referenceFor(reading)));
		}
		meters.checkCreditThresholds(reading.meterId(), consumed);
		// DESIGN 17.10: a tenancy that ended is settled on this reading if it is the final one, after its consumption
		// was billed to the tenant.
		settlements.settleIfFinal(reading);
	}

	/**
	 * The same reading always gives the same reference, so its CONSUMPTION entry can only be recorded once (the
	 * entry's unique key), whatever retries or redeliveries do.
	 */
	static UUID referenceFor(MeterReading reading) {
		return UUID.nameUUIDFromBytes(("reading:" + reading.meterId() + ":" + reading.readAt())
			.getBytes(StandardCharsets.UTF_8));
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
