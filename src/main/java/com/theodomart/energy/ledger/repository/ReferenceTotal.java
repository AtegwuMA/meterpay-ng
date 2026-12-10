package com.theodomart.energy.ledger.repository;

import java.util.UUID;

/** One row of {@link PostingRepository#sumRefundsByReference}. */
public record ReferenceTotal(UUID referenceId, long kobo) {

}
