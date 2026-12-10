package com.theodomart.energy.tariff.service;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;

public interface TariffService {

	/**
	 * Sets a new price for the landlord's building, creating the building's plan on first use. Someone else's
	 * building is a 404.
	 *
	 * @throws com.theodomart.energy.common.error.InvalidRequestException if the rate is not positive or the effective
	 * date is in the past
	 * @throws com.theodomart.energy.common.error.DuplicateResourceException if a version already starts at that moment
	 * @throws com.theodomart.energy.common.error.TemporarilyUnavailableException if the cached price cannot be dropped,
	 * with nothing saved
	 */
	TariffVersionView addVersion(UUID landlordId, UUID buildingId, NewTariffVersion command);

	/**
	 * Withdraws a version that has not started yet (M7-04a), so its start time can be scheduled again. A version
	 * that is not one of this landlord's building's versions is a 404.
	 *
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if the version has started, so it
	 * may have priced a purchase and can only be followed by a newer one, or was withdrawn already
	 * @throws com.theodomart.energy.common.error.TemporarilyUnavailableException if the cached price cannot be dropped,
	 * with nothing saved
	 */
	TariffVersionView withdrawVersion(UUID landlordId, UUID buildingId, UUID versionId);

	/**
	 * Newest effective date first, including versions that have not started and withdrawn ones. Someone else's
	 * building is a 404.
	 */
	Page<TariffVersionView> listVersions(UUID landlordId, UUID buildingId, int page, int size);

	/**
	 * The building's latest version that has started and the VAT rate in force, read at one single moment so a
	 * purchase at midnight cannot mix yesterday's price with today's VAT. Empty if the building has no tariff yet, or
	 * only future-dated ones. No ownership check: purchases price tenants' energy with this, and tenants do not own
	 * buildings. The price may come from the cache (DESIGN 17.18), the VAT rate never does.
	 *
	 * @throws IllegalStateException if no VAT rate is in force: the migrations seed one, so this is a broken database
	 */
	Optional<ActivePricing> findActivePricing(UUID buildingId);

}
