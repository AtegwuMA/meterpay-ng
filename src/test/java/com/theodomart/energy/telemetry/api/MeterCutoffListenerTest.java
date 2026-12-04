package com.theodomart.energy.telemetry.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.theodomart.energy.telemetry.service.SupplyService;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class MeterCutoffListenerTest {

	private final SupplyService supply = mock();

	private final MeterCutoffListener listener = new MeterCutoffListener(supply, JsonMapper.builder().build());

	private final UUID meter = UUID.randomUUID();

	@Test
	void aCutoffEventOpensTheRelay() {
		listener.onEvent(record("""
				{"eventId": "%s", "eventType": "MeterCutoff", "aggregateType": "METER", "aggregateId": "%s",
				"payload": {"meterId": "%s", "creditBalanceWh": -12}}""".formatted(UUID.randomUUID(), meter, meter)));

		verify(supply).cutOff(meter);
	}

	@Test
	void otherEventsAreSkipped() {
		listener.onEvent(record("""
				{"eventType": "LowCredit", "payload": {"meterId": "%s"}}""".formatted(meter)));

		verifyNoInteractions(supply);
	}

	@Test
	void aMalformedEventFails() {
		assertThatThrownBy(() -> listener.onEvent(record("not json"))).isInstanceOf(JacksonException.class);
		assertThatThrownBy(() -> listener.onEvent(record("""
				{"eventType": "MeterCutoff", "payload": {}}"""))).isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(supply);
	}

	private ConsumerRecord<String, String> record(String value) {
		return new ConsumerRecord<>("energy.events.v1", 0, 0, meter.toString(), value);
	}

}
