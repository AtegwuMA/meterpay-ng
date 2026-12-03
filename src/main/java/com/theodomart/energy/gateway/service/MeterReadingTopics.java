package com.theodomart.energy.gateway.service;

/** Kafka topic for meter readings (DESIGN 8.4). Gateways publish to it; telemetry consumes it. */
public final class MeterReadingTopics {

	public static final String METER_READINGS = "meter.readings.v1";

	/** Readings that could not be stored, kept for a person to inspect and replay. */
	public static final String METER_READINGS_DLT = "meter.readings.v1.DLT";

	private MeterReadingTopics() {
	}

}
