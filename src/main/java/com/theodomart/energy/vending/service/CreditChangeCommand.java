package com.theodomart.energy.vending.service;

import com.theodomart.energy.common.domain.Energy;
import java.util.Objects;
import java.util.UUID;

/**
 * One change to a meter's credit.
 *
 * @param referenceId what caused it (a purchase, a reading); with the type, unique, so a retry changes nothing
 * @throws IllegalArgumentException if the delta's sign does not fit the type: a bug in the caller
 */
public record CreditChangeCommand(UUID meterId, CreditEntryType type, Energy delta, UUID referenceId) {

	public CreditChangeCommand {
		Objects.requireNonNull(meterId, "meterId");
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(delta, "delta");
		Objects.requireNonNull(referenceId, "referenceId");
		if (!type.allows(delta.wh())) {
			throw new IllegalArgumentException(type + " cannot change credit by " + delta.wh() + " Wh");
		}
	}

}
