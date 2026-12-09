package com.theodomart.energy.audit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditRecordTest {

	private final UUID target = UUID.randomUUID();

	@Test
	void theSystemActsWithNoActor() {
		AuditRecord record = new AuditRecord(null, "TOP_UP_PAID", "PAYMENT_INTENT", target, Map.of());

		assertThat(record.actorId()).isNull();
	}

	@Test
	void thePayloadIsCopiedSoTheCallerCannotChangeItAfterwards() {
		Map<String, Object> payload = new HashMap<>(Map.of("amountKobo", 100L));
		AuditRecord record = new AuditRecord(null, "TOP_UP_PAID", "PAYMENT_INTENT", target, payload);

		payload.put("amountKobo", 999L);

		assertThat(record.payload().get("amountKobo")).isEqualTo(100L);
	}

	@Test
	void whatHappenedAndToWhatAreRequired() {
		assertThatThrownBy(() -> new AuditRecord(null, null, "METER", target, Map.of()))
			.isInstanceOf(NullPointerException.class);
		assertThatThrownBy(() -> new AuditRecord(null, "METER_SUSPENDED", null, target, Map.of()))
			.isInstanceOf(NullPointerException.class);
		assertThatThrownBy(() -> new AuditRecord(null, "METER_SUSPENDED", "METER", null, Map.of()))
			.isInstanceOf(NullPointerException.class);
		assertThatThrownBy(() -> new AuditRecord(null, "METER_SUSPENDED", "METER", target, null))
			.isInstanceOf(NullPointerException.class);
	}

}
