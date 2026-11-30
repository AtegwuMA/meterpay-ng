package com.theodomart.energy.vending.service;

import java.time.Instant;
import java.util.UUID;

/** A recorded change to a meter's credit. {@code type} is a string, as other modules may not use the enum's home. */
public record CreditEntryView(UUID entryId, UUID meterId, String type, long deltaWh, long balanceAfterWh,
		UUID referenceId, Instant createdAt) {

}
