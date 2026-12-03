package com.theodomart.energy.vending.service;

import java.util.UUID;

/**
 * What a purchase of this amount would give at today's price, worked out by the same calculator, so clients only
 * display numbers and never do the arithmetic themselves.
 *
 * @param rateKoboPerKwh the landlord's rate, before VAT and the fee
 * @param allInKoboPerKwh what the tenant pays per kWh, VAT and fee included, rounded half up; null when the amount
 * buys no energy
 */
public record QuoteView(UUID meterId, long amountKobo, int vatBasisPoints, long vatKobo, long feeKobo, long netKobo,
		long energyWh, long rateKoboPerKwh, Long allInKoboPerKwh, UUID tariffVersionId) {

}
