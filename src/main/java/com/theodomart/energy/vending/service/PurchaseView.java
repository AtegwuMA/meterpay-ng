package com.theodomart.energy.vending.service;

import java.time.Instant;
import java.util.UUID;

/**
 * A purchase and its receipt: what was paid, how it split, and the energy it bought. {@code vatKobo + feeKobo +
 * netKobo} always equals {@code amountKobo}.
 */
public record PurchaseView(UUID id, UUID meterId, String status, long amountKobo, int vatBasisPoints, long vatKobo,
		long feeKobo, long netKobo, long energyWh, UUID tariffVersionId, Instant createdAt) {

}
