package com.theodomart.energy.telemetry.service;

import com.theodomart.energy.meter.service.MeterView;
import java.time.Instant;
import java.util.UUID;

/**
 * @param meter the new meter, with the credit on it
 * @param creditMovedWh below zero if the old meter owed energy
 * @param unbilledGap true if use since {@code unbilledSince} may be missing from the old meter's last reading
 */
public record MeterReplacementView(UUID replacedMeterId, MeterView meter, long creditMovedWh, boolean unbilledGap,
		Instant unbilledSince) {

}
