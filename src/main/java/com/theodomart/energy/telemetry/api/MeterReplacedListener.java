package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.outbox.service.EventTopics;
import com.theodomart.energy.telemetry.event.MeterReplaced;
import com.theodomart.energy.telemetry.service.SupplyService;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns {@code MeterReplaced} into credit on the new device (DESIGN 17.1, M7-07). Every other event on the topic is
 * skipped. A duplicate is harmless: the push has a fixed reference, which a device applies once.
 */
@Component
public class MeterReplacedListener {

	static final String GROUP = "telemetry-replacement";

	private static final Logger log = LoggerFactory.getLogger(MeterReplacedListener.class);

	private final SupplyService supply;

	private final ObjectMapper json;

	public MeterReplacedListener(SupplyService supply, ObjectMapper json) {
		this.supply = supply;
		this.json = json;
	}

	// A device command like the cutoff's, so it shares that consumer's retry policy and its auto-startup switch.
	@KafkaListener(id = GROUP, groupId = GROUP, topics = EventTopics.ENERGY_EVENTS,
			containerFactory = "supplyContainerFactory", properties = "auto.offset.reset=earliest",
			autoStartup = "${meterpay.telemetry.supply.auto-startup:true}")
	void onEvent(ConsumerRecord<String, String> record) {
		JsonNode envelope = json.readTree(record.value());
		if (!MeterReplaced.TYPE.equals(envelope.path("eventType").asString(""))) {
			return;
		}
		JsonNode payload = envelope.path("payload");
		UUID replacedId = UUID.fromString(payload.path("meterId").asString(""));
		UUID replacementId = UUID.fromString(payload.path("replacementMeterId").asString(""));
		log.info("Replacement credit requested: eventId={} meterId={} replacementMeterId={}",
				envelope.path("eventId").asString(""), replacedId, replacementId);
		supply.startReplacement(replacementId, replacedId, payload.path("creditMovedWh").asLong());
	}

}
