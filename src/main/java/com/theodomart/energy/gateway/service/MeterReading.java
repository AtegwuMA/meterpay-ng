package com.theodomart.energy.gateway.service;

import java.time.Instant;
import java.util.UUID;

/**
 * What a meter reports, as published to {@link MeterReadingTopics#METER_READINGS} keyed by meter id (DESIGN 8.3).
 * The register is cumulative, so a lost reading loses no consumption: the next one carries it.
 *
 * @param voltageDv decivolts, or null if the device does not report it
 * @param powerW whole watts at the moment of reading, or null if the device does not report it
 * @param readAt when the meter took the reading, by its own clock
 */
public record MeterReading(UUID meterId, long registerWh, Integer voltageDv, Integer powerW, boolean relayClosed,
		Instant readAt) {

}
