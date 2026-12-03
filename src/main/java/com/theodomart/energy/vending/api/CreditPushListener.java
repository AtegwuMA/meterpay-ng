package com.theodomart.energy.vending.api;

import com.theodomart.energy.outbox.service.EventTopics;
import com.theodomart.energy.vending.event.EnergyPurchased;
import com.theodomart.energy.vending.service.CreditPushService;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns {@code EnergyPurchased} into a credit push (DESIGN 8.2 step 5). Every other event on the topic is skipped.
 * Delivery is at least once, and the push is safe to repeat, so a duplicate needs no table of seen event ids: the
 * purchase's own status says whether it is done.
 */
@Component
public class CreditPushListener {

	static final String GROUP = "vending-credit-push";

	private static final Logger log = LoggerFactory.getLogger(CreditPushListener.class);

	private final CreditPushService pushes;

	private final ObjectMapper json;

	public CreditPushListener(CreditPushService pushes, ObjectMapper json) {
		this.pushes = pushes;
		this.json = json;
	}

	// earliest: a new consumer group (a first deployment) starts from the oldest event kept, so no purchase made
	// before it joined is missed. Pushing an old purchase again is harmless. auto-startup is off in tests except
	// where a test turns it on, so cached test contexts do not compete for the same group's partitions.
	@KafkaListener(id = GROUP, groupId = GROUP, topics = EventTopics.ENERGY_EVENTS,
			containerFactory = "creditPushContainerFactory", properties = "auto.offset.reset=earliest",
			autoStartup = "${meterpay.vending.credit-push.auto-startup:true}")
	void onEvent(ConsumerRecord<String, String> record) {
		JsonNode envelope = json.readTree(record.value());
		if (!EnergyPurchased.TYPE.equals(envelope.path("eventType").asString(""))) {
			return;
		}
		JsonNode payload = envelope.path("payload");
		UUID purchaseId = UUID.fromString(payload.path("purchaseId").asString(""));
		log.info("Credit push requested: eventId={} purchaseId={}", envelope.path("eventId").asString(""),
				purchaseId);
		pushes.push(purchaseId, payload.path("meterWasCutOff").asBoolean(false));
	}

}
