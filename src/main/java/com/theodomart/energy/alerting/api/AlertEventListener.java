package com.theodomart.energy.alerting.api;

import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import com.theodomart.energy.meter.event.LowCredit;
import com.theodomart.energy.meter.event.MeterCutoff;
import com.theodomart.energy.meter.event.MeterTamperDetected;
import com.theodomart.energy.outbox.service.EventTopics;
import com.theodomart.energy.telemetry.event.MeterReplaced;
import com.theodomart.energy.telemetry.event.MeterSettled;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Raises alerts from the events on {@code energy.events.v1} (DESIGN 8.4, M7-01). One alert per event, keyed by the
 * event's id, so a redelivery changes nothing. Events that need no alert are skipped.
 */
@Component
public class AlertEventListener {

	static final String GROUP = "alerting";

	private final AlertService alerts;

	private final ObjectMapper json;

	public AlertEventListener(AlertService alerts, ObjectMapper json) {
		this.alerts = alerts;
		this.json = json;
	}

	// earliest: a new group raises the alerts for events published before it first ran. auto-startup is off in
	// tests except where a test turns it on.
	@KafkaListener(id = GROUP, groupId = GROUP, topics = EventTopics.ENERGY_EVENTS,
			containerFactory = "alertingContainerFactory", properties = "auto.offset.reset=earliest",
			autoStartup = "${meterpay.alerting.auto-startup:true}")
	void onEvent(ConsumerRecord<String, String> record) {
		JsonNode envelope = json.readTree(record.value());
		String type = alertTypeFor(envelope);
		if (type == null) {
			return;
		}
		JsonNode payload = envelope.path("payload");
		alerts.raise(new RaiseAlertCommand(uuid(envelope, "eventId"), uuid(payload, "meterId"), type,
				json.writeValueAsString(payload), instant(envelope, "occurredAt")));
	}

	/** Null for an event that raises no alert. */
	private static String alertTypeFor(JsonNode envelope) {
		return switch (envelope.path("eventType").asString("")) {
			case LowCredit.TYPE -> "LOW_CREDIT";
			case MeterCutoff.TYPE -> "CUTOFF";
			// A settlement on the final reading is routine; only one without it needs a person (DESIGN 17.10).
			case MeterSettled.TYPE ->
				"TIMEOUT".equals(envelope.path("payload").path("settledFrom").asString("")) ? "SETTLED_WITHOUT_FINAL_READING"
						: null;
			case MeterTamperDetected.TYPE -> "TAMPER_" + envelope.path("payload").path("rule").asString("");
			// A meter that reported until it was replaced lost nothing worth a look (DESIGN 17.1).
			case MeterReplaced.TYPE ->
				envelope.path("payload").path("unbilledGap").asBoolean(false) ? "METER_REPLACED_UNBILLED_GAP" : null;
			default -> null;
		};
	}

	private static UUID uuid(JsonNode node, String field) {
		return UUID.fromString(node.path(field).asString(""));
	}

	private static Instant instant(JsonNode node, String field) {
		try {
			return Instant.parse(node.path(field).asString(""));
		}
		catch (DateTimeParseException ex) {
			// Not retryable: the same bytes will never parse.
			throw new IllegalArgumentException("Bad " + field + " in event", ex);
		}
	}

}
