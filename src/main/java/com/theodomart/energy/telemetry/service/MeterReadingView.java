package com.theodomart.energy.telemetry.service;

import java.time.Instant;

/** One stored reading, as the readings endpoint shows it. {@code voltageDv} and {@code powerW} may be null. */
public record MeterReadingView(Instant readAt, long registerWh, Integer voltageDv, Integer powerW,
		boolean relayClosed) {

}
