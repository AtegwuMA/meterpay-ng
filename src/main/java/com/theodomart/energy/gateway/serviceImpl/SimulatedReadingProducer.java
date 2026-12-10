package com.theodomart.energy.gateway.serviceImpl;

import com.theodomart.energy.common.web.CorrelationIdFilter;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceReading;
import com.theodomart.energy.meter.service.InstalledMeterView;
import com.theodomart.energy.meter.service.MeterService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Makes the simulated meters report, so the platform runs end to end with no hardware (M6-02, DESIGN 8.3). On every
 * tick each simulated meter on a unit takes a reading from {@link SimulatedMeterGateway}, which adds the energy drawn
 * since its last reading only while its relay is closed, and the reading is published to {@code meter.readings.v1}
 * keyed by meter id.
 * <p>
 * Demand follows {@link HouseholdLoadProfile} by Lagos time, scaled per meter (some flats use more than others) and
 * varied by up to 20% each reading. Publishing is fire and forget: the register is cumulative, so a lost reading
 * loses no consumption.
 * <p>
 * Needs both {@code meterpay.gateway.simulator.enabled} and {@code meterpay.gateway.simulator.readings.enabled}: on
 * in {@code local}, off in {@code test} so no test context publishes in the background. One instance only, like the
 * simulator's device state.
 */
@Component
@ConditionalOnProperty(prefix = "meterpay.gateway.simulator", name = { "enabled", "readings.enabled" },
		havingValue = "true")
public class SimulatedReadingProducer {

	/** The simulated flats are in Nigeria, whatever zone the server runs in. */
	static final ZoneId LOCAL_TIME = ZoneId.of("Africa/Lagos");

	private static final Logger log = LoggerFactory.getLogger(SimulatedReadingProducer.class);

	/** Where a register starts when a meter has never reported: anywhere a used meter's counter might be. */
	private static final long MAX_STARTING_REGISTER_WH = 5_000_000;

	private final MeterService meters;

	private final SimulatedMeterGateway devices;

	private final KafkaTemplate<String, String> kafka;

	private final ObjectMapper json;

	private final Clock clock;

	private final RandomGenerator random;

	@Autowired
	public SimulatedReadingProducer(MeterService meters, SimulatedMeterGateway devices,
			KafkaTemplate<String, String> kafka, ObjectMapper json, Clock clock) {
		// Not RandomGenerator.getDefault(): its algorithm is in the jdk.random module, which a JRE image leaves out.
		this(meters, devices, kafka, json, clock, new Random());
	}

	SimulatedReadingProducer(MeterService meters, SimulatedMeterGateway devices, KafkaTemplate<String, String> kafka,
			ObjectMapper json, Clock clock, RandomGenerator random) {
		this.meters = meters;
		this.devices = devices;
		this.kafka = kafka;
		this.json = json;
		this.clock = clock;
		this.random = random;
	}

	/** Returns how many readings this tick sent to Kafka (not how many Kafka acknowledged). */
	@Scheduled(initialDelayString = "${meterpay.gateway.simulator.readings.interval}",
			fixedDelayString = "${meterpay.gateway.simulator.readings.interval}")
	public int publishReadings() {
		MDC.put(CorrelationIdFilter.MDC_KEY, "readings-" + UUID.randomUUID());
		try {
			Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
			List<InstalledMeterView> installed = meters.installedMeters(SimulatedMeterGateway.GATEWAY_TYPE);
			int sent = 0;
			for (InstalledMeterView meter : installed) {
				try {
					publish(read(meter, now));
					sent++;
				}
				catch (RuntimeException ex) {
					// One meter must not stop the rest; it reports again next tick.
					log.warn("Simulated reading not sent: meterId={} error={}", meter.meterId(),
							ex.getClass().getSimpleName());
				}
			}
			log.debug("Simulated readings sent: count={}", sent);
			return sent;
		}
		finally {
			MDC.remove(CorrelationIdFilter.MDC_KEY);
		}
	}

	MeterReading read(InstalledMeterView meter, Instant now) {
		long startingRegister = meter.lastRegisterWh() != null ? meter.lastRegisterWh()
				: random.nextLong(MAX_STARTING_REGISTER_WH);
		RelayState relay = "CUTOFF".equals(meter.status()) ? RelayState.OPEN : RelayState.CLOSED;
		devices.adopt(meter.meterId(), startingRegister, relay);

		DeviceReading reading = devices.measure(meter.meterId(), demandW(meter.meterId(), now), now);
		int voltageDv = 2_200 + random.nextInt(201);
		return new MeterReading(meter.meterId(), reading.registerWh(), voltageDv, reading.powerW(),
				reading.relay() == RelayState.CLOSED, now);
	}

	/** The profile for this time of day, scaled to 60% to 140% for this meter and varied by up to 20% per reading. */
	int demandW(UUID meterId, Instant now) {
		int profile = HouseholdLoadProfile.wattsAt(now.atZone(LOCAL_TIME).toLocalTime());
		int householdPercent = 60 + Math.floorMod(meterId.hashCode(), 81);
		int noisePercent = 80 + random.nextInt(41);
		return profile * householdPercent / 100 * noisePercent / 100;
	}

	private void publish(MeterReading reading) {
		String key = reading.meterId().toString();
		kafka.send(MeterReadingTopics.METER_READINGS, key, json.writeValueAsString(reading))
			.whenComplete((result, ex) -> {
				if (ex != null) {
					log.warn("Simulated reading lost: meterId={} readAt={} error={}", key, reading.readAt(),
							ex.getClass().getSimpleName());
				}
			});
	}

}
