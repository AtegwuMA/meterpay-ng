package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.meter.event.MeterCutoff;
import com.theodomart.energy.outbox.service.EventTopics;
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
 * Turns {@code MeterCutoff} into an open relay (DESIGN 7.2, M6-05). Every other event on the topic is skipped. A
 * duplicate is harmless: the meter's current state decides what the relay should be.
 */
@Component
public class MeterCutoffListener {

	static final String GROUP = "telemetry-supply";

	private static final Logger log = LoggerFactory.getLogger(MeterCutoffListener.class);

	private final SupplyService supply;

	private final ObjectMapper json;

	public MeterCutoffListener(SupplyService supply, ObjectMapper json) {
		this.supply = supply;
		this.json = json;
	}

	// earliest, as for the credit push: a new group misses no cutoff, and replaying an old one changes nothing once
	// the meter has been restored. auto-startup is off in tests except where a test turns it on.
	@KafkaListener(id = GROUP, groupId = GROUP, topics = EventTopics.ENERGY_EVENTS,
			containerFactory = "supplyContainerFactory", properties = "auto.offset.reset=earliest",
			autoStartup = "${meterpay.telemetry.supply.auto-startup:true}")
	void onEvent(ConsumerRecord<String, String> record) {
		JsonNode envelope = json.readTree(record.value());
		if (!MeterCutoff.TYPE.equals(envelope.path("eventType").asString(""))) {
			return;
		}
		UUID meterId = UUID.fromString(envelope.path("payload").path("meterId").asString(""));
		log.info("Cutoff requested: eventId={} meterId={}", envelope.path("eventId").asString(""), meterId);
		supply.cutOff(meterId);
	}

}
