package com.theodomart.energy.vending.repository;

import java.util.UUID;

/** One row of {@link MeterCreditEntryRepository#sumConsumptionByMeter}. */
public record MeterEnergy(UUID meterId, long wh) {

}
