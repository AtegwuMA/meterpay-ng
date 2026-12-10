package com.theodomart.energy.vending.repository;

import com.theodomart.energy.vending.service.SalesTotals;
import java.util.UUID;

/** One row of {@link EnergyPurchaseRepository#sumByMeter}. */
public record MeterSales(UUID meterId, long purchases, long grossKobo, long vatKobo, long feeKobo, long netKobo,
		long energyWh) {

	public SalesTotals totals() {
		return new SalesTotals(purchases, grossKobo, vatKobo, feeKobo, netKobo, energyWh);
	}

}
