package com.theodomart.energy.meter.domain;

/**
 * What a reading meant for the meter.
 *
 * @param billableWh the energy to bill for it, never negative
 * @param tamper the tamper rule it broke, or null
 */
public record RecordedReading(long billableWh, TamperRule tamper) {

	static final RecordedReading NOTHING = new RecordedReading(0, null);

}
