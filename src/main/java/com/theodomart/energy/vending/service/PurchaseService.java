package com.theodomart.energy.vending.service;

import com.theodomart.energy.common.domain.Money;
import java.util.UUID;

public interface PurchaseService {

	/**
	 * Buys energy for the meter from the tenant's wallet (DESIGN 8.2), all in one transaction: the money moves, the
	 * purchase is recorded, the meter is credited and {@code EnergyPurchased} is written to the outbox, or none of it
	 * happens. The same key again returns the first purchase and changes nothing.
	 *
	 * @param clientKey the client's Idempotency-Key header
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter, or the tenant
	 * is not the current tenant of its unit
	 * @throws MeterNotOperationalException if the meter is suspended or decommissioned, or its building has no price
	 * @throws com.theodomart.energy.ledger.service.InsufficientWalletBalanceException if the wallet is short
	 * @throws com.theodomart.energy.common.error.InvalidRequestException if the amount would buy no energy
	 * @throws com.theodomart.energy.common.error.IdempotencyConflictException if the key was used for a different
	 * purchase
	 */
	PurchaseResult purchase(UUID tenantId, UUID meterId, String clientKey, Money amount);

	/** {@code created} is false when this is a repeat of an earlier request with the same key. */
	record PurchaseResult(PurchaseView purchase, boolean created) {

	}

}
