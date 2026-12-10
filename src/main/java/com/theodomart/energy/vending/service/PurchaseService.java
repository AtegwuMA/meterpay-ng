package com.theodomart.energy.vending.service;

import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.security.service.CurrentUser;
import java.util.UUID;
import org.springframework.data.domain.Page;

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

	/**
	 * What {@link #purchase} would give for this amount now, without buying anything or touching the wallet. The same
	 * access and meter rules as a purchase, so a quote is never shown for what cannot be bought. An amount that buys no
	 * energy is quoted, with {@code allInKoboPerKwh} null, rather than refused: the quote is how a client finds out.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter, or the tenant
	 * is not the current tenant of its unit
	 * @throws MeterNotOperationalException if the meter is suspended or decommissioned, or its building has no price
	 */
	QuoteView quote(UUID tenantId, UUID meterId, Money amount);

	/**
	 * Purchases on the meter and on any other meter its unit has had, since a replaced meter's credit moved to the next
	 * (DESIGN 17.1). Newest first. The landlord sees every tenant's; a tenant sees only their own, never an earlier
	 * occupant's.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter, or the caller is
	 * neither its landlord nor the current tenant of its unit
	 */
	Page<PurchaseView> history(CurrentUser user, UUID meterId, int page, int size);

	/** {@code created} is false when this is a repeat of an earlier request with the same key. */
	record PurchaseResult(PurchaseView purchase, boolean created) {

	}

}
