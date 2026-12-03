package com.theodomart.energy.vending.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.theodomart.energy.vending.service.CreditPushService;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class CreditPushListenerTest {

	private final CreditPushService pushes = mock();

	private final CreditPushListener listener = new CreditPushListener(pushes, JsonMapper.builder().build());

	private final UUID purchase = UUID.randomUUID();

	@Test
	void anEnergyPurchaseIsPushed() {
		listener.onEvent(record(envelope("EnergyPurchased", """
				{"purchaseId": "%s", "meterWasCutOff": true, "energyWh": 8103}""".formatted(purchase))));

		verify(pushes).push(purchase, true);
	}

	@Test
	void aMissingCutOffFlagMeansTheMeterWasNot() {
		listener.onEvent(record(envelope("EnergyPurchased", "{\"purchaseId\": \"%s\"}".formatted(purchase))));

		verify(pushes).push(purchase, false);
	}

	@Test
	void otherEventsOnTheTopicAreSkipped() {
		listener.onEvent(record(envelope("WalletToppedUp", "{\"intentId\": \"%s\"}".formatted(purchase))));

		verifyNoInteractions(pushes);
	}

	@Test
	void aMalformedEventFailsSoItIsLoggedNotRetried() {
		assertThatThrownBy(() -> listener.onEvent(record("not json"))).isInstanceOf(JacksonException.class);
		assertThatThrownBy(() -> listener.onEvent(record(envelope("EnergyPurchased", "{}"))))
			.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(pushes);
	}

	private static String envelope(String type, String payload) {
		return """
				{"eventId": "%s", "eventType": "%s", "aggregateType": "X", "aggregateId": "%s",
				"occurredAt": "2026-12-03T12:00:00Z", "payload": %s}
				""".formatted(UUID.randomUUID(), type, UUID.randomUUID(), payload);
	}

	private static ConsumerRecord<String, String> record(String value) {
		return new ConsumerRecord<>("energy.events.v1", 0, 0, "key", value);
	}

}
