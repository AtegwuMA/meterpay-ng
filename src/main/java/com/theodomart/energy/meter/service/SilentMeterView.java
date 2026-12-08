package com.theodomart.energy.meter.service;

import java.time.Instant;
import java.util.UUID;

/** A meter in service whose newest reading is old (M7-02). */
public record SilentMeterView(UUID meterId, UUID unitId, Instant lastReadingAt) {

}
