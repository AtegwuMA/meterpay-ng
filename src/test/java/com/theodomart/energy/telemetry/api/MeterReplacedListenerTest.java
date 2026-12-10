package com.theodomart.energy.telemetry.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.theodomart.energy.telemetry.service.SupplyService;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MeterReplacedListenerTest {

	private final SupplyService supply = mock();

	private final MeterReplacedListener listener = new MeterReplacedListener(supply, JsonMapper.builder().build());

	private final UUID old = UUID.randomUUID();

	private final UUID replacement = UUID.randomUUID();

	@Test
	void aReplacementLoadsItsCreditOnTheNewMeter() {
		listener.onEvent(record("MeterReplaced", replacement.toString()));

		verify(supply).startReplacement(replacement, old, 7_103);
	}

	@Test
	void otherEventsAreSkipped() {
		listener.onEvent(record("MeterCutoff", replacement.toString()));

		verifyNoInteractions(supply);
	}

	@Test
	void aMalformedEventFailsAsNotRetryable() {
		assertThatThrownBy(() -> listener.onEvent(record("MeterReplaced", "not-an-id")))
			.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(supply);
	}

	private ConsumerRecord<String, String> record(String eventType, String replacementId) {
		return new ConsumerRecord<>("energy.events.v1", 0, 0, old.toString(), """
				{"eventId": "%s", "eventType": "%s", "payload": {"meterId": "%s", "replacementMeterId": "%s",
				"creditMovedWh": 7103}}""".formatted(UUID.randomUUID(), eventType, old, replacementId));
	}

}
