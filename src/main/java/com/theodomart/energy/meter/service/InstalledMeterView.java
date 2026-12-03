package com.theodomart.energy.meter.service;

import java.util.UUID;

/**
 * A meter on a unit and not decommissioned, as the reading simulator needs it (M6-02): its state, and the register it
 * last reported, or null if it has never reported, so a restarted simulator carries on from where it was.
 */
public record InstalledMeterView(UUID meterId, String status, Long lastRegisterWh) {

}
