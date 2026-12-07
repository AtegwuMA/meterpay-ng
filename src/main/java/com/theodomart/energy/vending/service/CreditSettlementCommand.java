package com.theodomart.energy.vending.service;

import java.util.Objects;
import java.util.UUID;

/**
 * Settle a meter's credit when its tenancy ends (DESIGN 17.10).
 *
 * @param creditWh the meter's credit after its final reading, read under the meter's lock; may be negative
 */
public record CreditSettlementCommand(UUID tenancyId, UUID tenantId, UUID landlordId, UUID meterId, long creditWh) {

	public CreditSettlementCommand {
		Objects.requireNonNull(tenancyId, "tenancyId");
		Objects.requireNonNull(tenantId, "tenantId");
		Objects.requireNonNull(landlordId, "landlordId");
		Objects.requireNonNull(meterId, "meterId");
	}

}
