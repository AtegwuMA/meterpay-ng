package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Stores every reading published to {@code meter.readings.v1} (DESIGN 8.3). Idempotent: a reading delivered twice is
 * refused by the table's key. Keyed by meter id, so one meter's readings arrive in the order they were published.
 */
@Component
public class MeterReadingListener {

	static final String GROUP = "telemetry-ingestion";

	private final ReadingIngestionService ingestion;

	private final ObjectMapper json;

	public MeterReadingListener(ReadingIngestionService ingestion, ObjectMapper json) {
		this.ingestion = ingestion;
		this.json = json;
	}

	// earliest: a new consumer group starts from the oldest reading kept rather than skipping what arrived before
	// it. auto-startup is off in tests except where a test turns it on.
	@KafkaListener(id = GROUP, groupId = GROUP, topics = MeterReadingTopics.METER_READINGS,
			containerFactory = "readingsContainerFactory", properties = "auto.offset.reset=earliest",
			autoStartup = "${meterpay.telemetry.ingestion.auto-startup:true}")
	void onReading(ConsumerRecord<String, String> record) {
		MeterReading reading = json.readValue(record.value(), MeterReading.class);
		if (reading.meterId() != null && record.key() != null && !record.key().equals(reading.meterId().toString())) {
			// The key decides the partition, and so the order. A reading under another meter's key could overtake
			// or trail its own meter's readings.
			throw new IllegalArgumentException(
					"Reading keyed " + record.key() + " is for meter " + reading.meterId());
		}
		ingestion.ingest(reading);
	}

}
