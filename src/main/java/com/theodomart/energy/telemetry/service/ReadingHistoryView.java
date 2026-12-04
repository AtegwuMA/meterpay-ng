package com.theodomart.energy.telemetry.service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A meter's readings from {@code from} (included) to {@code to} (excluded), oldest first. The bounds are echoed
 * because either may have been defaulted.
 */
public record ReadingHistoryView(UUID meterId, Instant from, Instant to, List<MeterReadingView> readings) {

}
