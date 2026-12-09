package com.theodomart.energy.tariff.service;

import java.time.Instant;
import java.util.UUID;

/**
 * {@code active} is true for the one version in force when this view was made. {@code withdrawnAt} is null unless the
 * landlord withdrew the version before it started.
 */
public record TariffVersionView(UUID id, UUID buildingId, String planName, long rateKoboPerKwh, int platformFeeBasisPoints,
		Instant effectiveFrom, boolean active, Instant createdAt, Instant withdrawnAt) {

}
