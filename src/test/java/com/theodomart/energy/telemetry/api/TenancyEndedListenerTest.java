package com.theodomart.energy.telemetry.api;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.theodomart.energy.telemetry.service.SettlementService;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TenancyEndedListenerTest {

	private final SettlementService settlements = mock();

	private final TenancyEndedListener listener = new TenancyEndedListener(settlements, JsonMapper.builder().build());

	private final UUID tenancy = UUID.randomUUID();

	private final UUID unit = UUID.randomUUID();

	private final UUID tenant = UUID.randomUUID();

	private final UUID landlord = UUID.randomUUID();

	@Test
	void aTenancyEndBeginsItsSettlement() {
		listener.onEvent(record(event("2026-12-07T10:15:30.123456Z")));

		verify(settlements).begin(tenancy, unit, tenant, landlord, Instant.parse("2026-12-07T10:15:30.123456Z"));
	}

	@Test
	void otherEventsAreSkipped() {
		listener.onEvent(record("{\"eventType\": \"MeterCutoff\", \"payload\": {}}"));

		verifyNoInteractions(settlements);
	}

	@Test
	void aMalformedEventFailsAsNotRetryable() {
		assertThatThrownBy(() -> listener.onEvent(record(event("yesterday"))))
			.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(settlements);
	}

	private String event(String endedAt) {
		return """
				{"eventId": "%s", "eventType": "TenancyEnded", "payload": {"tenancyId": "%s", "unitId": "%s",
				"tenantId": "%s", "landlordId": "%s", "endedAt": "%s"}}"""
			.formatted(UUID.randomUUID(), tenancy, unit, tenant, landlord, endedAt);
	}

	private ConsumerRecord<String, String> record(String value) {
		return new ConsumerRecord<>("energy.events.v1", 0, 0, tenancy.toString(), value);
	}

}
