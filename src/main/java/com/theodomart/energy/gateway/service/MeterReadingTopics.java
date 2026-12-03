package com.theodomart.energy.gateway.service;

/** Kafka topic for meter readings (DESIGN 8.4). Gateways publish to it; telemetry consumes it. */
public final class MeterReadingTopics {

	public static final String METER_READINGS = "meter.readings.v1";

	private MeterReadingTopics() {
	}

}
