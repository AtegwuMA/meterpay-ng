package com.theodomart.energy.telemetry.service;

import java.util.UUID;

/** A tenancy that ended and the meter its unused credit was refunded from. */
public record SettledTenancy(UUID tenancyId, UUID meterId) {

}
