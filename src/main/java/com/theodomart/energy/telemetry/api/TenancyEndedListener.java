package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.outbox.service.EventTopics;
import com.theodomart.energy.property.event.TenancyEnded;
import com.theodomart.energy.telemetry.service.SettlementService;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns {@code TenancyEnded} into a pending settlement and an open relay (DESIGN 17.10). Every other event on the
 * topic is skipped. A duplicate is harmless: the settlement table is keyed by tenancy.
 */
@Component
public class TenancyEndedListener {

	static final String GROUP = "telemetry-settlement";

	private static final Logger log = LoggerFactory.getLogger(TenancyEndedListener.class);

	private final SettlementService settlements;

	private final ObjectMapper json;

	public TenancyEndedListener(SettlementService settlements, ObjectMapper json) {
		this.settlements = settlements;
		this.json = json;
	}

	// The supply consumer's retry policy fits: what can fail here is the relay command. auto-startup is off in tests
	// except where a test turns it on.
	@KafkaListener(id = GROUP, groupId = GROUP, topics = EventTopics.ENERGY_EVENTS,
			containerFactory = "supplyContainerFactory", properties = "auto.offset.reset=earliest",
			autoStartup = "${meterpay.telemetry.settlement.auto-startup:true}")
	void onEvent(ConsumerRecord<String, String> record) {
		JsonNode envelope = json.readTree(record.value());
		if (!TenancyEnded.TYPE.equals(envelope.path("eventType").asString(""))) {
			return;
		}
		JsonNode payload = envelope.path("payload");
		UUID tenancyId = uuid(payload, "tenancyId");
		log.info("Settlement requested: eventId={} tenancyId={}", envelope.path("eventId").asString(""), tenancyId);
		settlements.begin(tenancyId, uuid(payload, "unitId"), uuid(payload, "tenantId"), uuid(payload, "landlordId"),
				instant(payload, "endedAt"));
	}

	/** A bad timestamp is a malformed event, which no retry fixes (the error handler gives up on this at once). */
	private static Instant instant(JsonNode payload, String field) {
		try {
			return Instant.parse(payload.path(field).asString(""));
		}
		catch (DateTimeParseException ex) {
			throw new IllegalArgumentException("Unreadable " + field, ex);
		}
	}

	private static UUID uuid(JsonNode payload, String field) {
		return UUID.fromString(payload.path(field).asString(""));
	}

}
