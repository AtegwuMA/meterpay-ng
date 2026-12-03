package com.theodomart.energy.gateway.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import com.theodomart.energy.meter.service.InstalledMeterView;
import com.theodomart.energy.meter.service.MeterService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class SimulatedReadingProducerTest {

	/** 20:00 in Lagos: the evening peak, 1,300 W on the profile. */
	private static final Instant NOW = Instant.parse("2026-12-03T19:00:00Z");

	private final MeterService meters = mock();

	private final SimulatedMeterGateway devices = new SimulatedMeterGateway();

	@SuppressWarnings("unchecked")
	private final KafkaTemplate<String, String> kafka = mock();

	private final ObjectMapper json = JsonMapper.builder().build();

	private final SimulatedReadingProducer producer = new SimulatedReadingProducer(meters, devices, kafka, json,
			Clock.fixed(NOW, ZoneOffset.UTC), new SplittableRandom(42));

	private final UUID meter = UUID.randomUUID();

	@BeforeEach
	void kafkaAcceptsEverything() {
		when(kafka.send(anyString(), anyString(), anyString()))
			.thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
	}

	@Test
	void eachInstalledSimulatedMeterPublishesAReadingKeyedByItsId() {
		UUID other = UUID.randomUUID();
		when(meters.installedMeters("SIMULATED")).thenReturn(
				List.of(new InstalledMeterView(meter, "ACTIVE", 52_000L), new InstalledMeterView(other, "ACTIVE", 10L)));

		assertThat(producer.publishReadings()).isEqualTo(2);

		ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
		verify(kafka).send(eq(MeterReadingTopics.METER_READINGS), eq(meter.toString()), value.capture());
		JsonNode reading = json.readTree(value.getValue());
		assertThat(reading.get("meterId").asString()).isEqualTo(meter.toString());
		assertThat(reading.get("registerWh").asLong()).isEqualTo(52_000);
		assertThat(reading.get("relayClosed").asBoolean()).isTrue();
		assertThat(reading.get("readAt").asString()).isEqualTo("2026-12-03T19:00:00Z");
		assertThat(reading.get("voltageDv").asInt()).isBetween(2_200, 2_400);
		verify(kafka).send(eq(MeterReadingTopics.METER_READINGS), eq(other.toString()), anyString());
	}

	@Test
	void aMeterCarriesOnFromTheRegisterItLastReported() {
		MeterReading first = producer.read(new InstalledMeterView(meter, "ACTIVE", 52_000L), NOW);
		MeterReading next = producer.read(new InstalledMeterView(meter, "ACTIVE", 52_000L),
				NOW.plus(Duration.ofMinutes(1)));

		assertThat(first.registerWh()).isEqualTo(52_000);
		// The evening peak scaled by 60% to 140% and varied by 20%: 624 W to 2,184 W, so 10 to 36 Wh in a minute.
		assertThat(next.registerWh() - first.registerWh()).isBetween(10L, 37L);
		assertThat(next.powerW()).isBetween(624, 2_184);
	}

	@Test
	void aMeterThatNeverReportedStartsSomewhereAndCountsUpFromThere() {
		MeterReading first = producer.read(new InstalledMeterView(meter, "PROVISIONED", null), NOW);
		MeterReading next = producer.read(new InstalledMeterView(meter, "PROVISIONED", null),
				NOW.plus(Duration.ofMinutes(1)));

		assertThat(first.registerWh()).isBetween(0L, 5_000_000L);
		assertThat(next.registerWh()).isGreaterThan(first.registerWh());
	}

	@Test
	void aCutOffMeterHasItsRelayOpenAndDrawsNothing() {
		producer.read(new InstalledMeterView(meter, "CUTOFF", 52_000L), NOW);

		MeterReading next = producer.read(new InstalledMeterView(meter, "CUTOFF", 52_000L),
				NOW.plus(Duration.ofMinutes(10)));

		assertThat(next.relayClosed()).isFalse();
		assertThat(next.powerW()).isZero();
		assertThat(next.registerWh()).isEqualTo(52_000);
	}

	@Test
	void demandFollowsTheTimeOfDayInLagos() {
		// 03:00 in Lagos is 140 W on the profile, at most 140 x 1.4 x 1.2.
		int night = producer.demandW(meter, Instant.parse("2026-12-03T02:00:00Z"));
		int evening = producer.demandW(meter, NOW);

		assertThat(night).isBetween(67, 235);
		assertThat(evening).isBetween(624, 2_184);
	}

	@Test
	void oneMeterFailingDoesNotStopTheOthers() {
		UUID other = UUID.randomUUID();
		when(meters.installedMeters("SIMULATED")).thenReturn(
				List.of(new InstalledMeterView(meter, "ACTIVE", 1L), new InstalledMeterView(other, "ACTIVE", 1L)));
		when(kafka.send(anyString(), eq(meter.toString()), anyString()))
			.thenThrow(new IllegalStateException("broker gone"));

		assertThat(producer.publishReadings()).isEqualTo(1);
		verify(kafka).send(eq(MeterReadingTopics.METER_READINGS), eq(other.toString()), any());
	}

	@Test
	void readingsNeedTheSimulatorAndTheirOwnSwitch() {
		ApplicationContextRunner runner = new ApplicationContextRunner()
			.withBean(MeterService.class, () -> meters)
			.withBean(SimulatedMeterGateway.class, () -> devices)
			.withBean(KafkaTemplate.class, () -> kafka)
			.withBean(ObjectMapper.class, () -> json)
			.withBean(Clock.class, Clock::systemUTC)
			.withUserConfiguration(SimulatedReadingProducer.class);

		runner.withPropertyValues("meterpay.gateway.simulator.enabled=true",
				"meterpay.gateway.simulator.readings.enabled=true", "meterpay.gateway.simulator.readings.interval=PT1H")
			.run(context -> assertThat(context).hasSingleBean(SimulatedReadingProducer.class));
		runner.withPropertyValues("meterpay.gateway.simulator.enabled=false",
				"meterpay.gateway.simulator.readings.enabled=true")
			.run(context -> assertThat(context).doesNotHaveBean(SimulatedReadingProducer.class));
		runner.withPropertyValues("meterpay.gateway.simulator.enabled=true")
			.run(context -> assertThat(context).as("off by default").doesNotHaveBean(SimulatedReadingProducer.class));
	}

}
