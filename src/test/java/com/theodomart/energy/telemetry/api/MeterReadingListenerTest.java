package com.theodomart.energy.telemetry.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class MeterReadingListenerTest {

	private final ReadingIngestionService ingestion = mock();

	private final MeterReadingListener listener = new MeterReadingListener(ingestion, JsonMapper.builder().build());

	private final UUID meter = UUID.randomUUID();

	@Test
	void aReadingIsParsedAndIngested() {
		listener.onReading(record(meter.toString(), """
				{"meterId": "%s", "registerWh": 52010, "voltageDv": 2310, "powerW": 640, "relayClosed": true,
				"readAt": "2026-12-03T19:01:00Z"}""".formatted(meter)));

		verify(ingestion).ingest(
				new MeterReading(meter, 52_010, 2_310, 640, true, Instant.parse("2026-12-03T19:01:00Z")));
	}

	@Test
	void voltageAndPowerMayBeMissing() {
		listener.onReading(record(meter.toString(), """
				{"meterId": "%s", "registerWh": 7, "relayClosed": false, "readAt": "2026-12-03T19:01:00Z"}"""
			.formatted(meter)));

		verify(ingestion).ingest(new MeterReading(meter, 7, null, null, false, Instant.parse("2026-12-03T19:01:00Z")));
	}

	@Test
	void aReadingUnderAnotherMetersKeyIsRefused() {
		assertThatThrownBy(() -> listener.onReading(record(UUID.randomUUID().toString(), """
				{"meterId": "%s", "registerWh": 7, "relayClosed": true, "readAt": "2026-12-03T19:01:00Z"}"""
			.formatted(meter)))).isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(ingestion);
	}

	@Test
	void aMalformedMessageFailsSoItGoesToTheDlt() {
		assertThatThrownBy(() -> listener.onReading(record(meter.toString(), "not json")))
			.isInstanceOf(JacksonException.class);
		verifyNoInteractions(ingestion);
	}

	private static ConsumerRecord<String, String> record(String key, String value) {
		return new ConsumerRecord<>("meter.readings.v1", 0, 0, key, value);
	}

}
