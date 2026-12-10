package com.theodomart.energy.vending.service;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Totals for reports, each from one aggregate query however many meters there are. {@code from} is included and
 * {@code to} is not. A meter or tenancy with nothing to report is missing from the map. No access checks: the caller
 * decides whose meters it asks about.
 */
public interface EnergyReportService {

	/** Energy deducted from each meter's credit, positive, by when it was deducted. */
	Map<UUID, Long> consumedWh(Collection<UUID> meterIds, Instant from, Instant to);

	/** What was sold on each meter, by when it was bought. */
	Map<UUID, SalesTotals> sales(Collection<UUID> meterIds, Instant from, Instant to);

	/** The landlord's share of the refund at the end of each tenancy (DESIGN 17.10), as the ledger has it. */
	Map<UUID, Long> refundedByLandlordKobo(UUID landlordId, Collection<UUID> tenancyIds);

}
