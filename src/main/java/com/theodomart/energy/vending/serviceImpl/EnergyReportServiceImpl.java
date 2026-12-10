package com.theodomart.energy.vending.serviceImpl;

import com.theodomart.energy.ledger.service.AccountRef;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.vending.repository.EnergyPurchaseRepository;
import com.theodomart.energy.vending.repository.MeterCreditEntryRepository;
import com.theodomart.energy.vending.repository.MeterEnergy;
import com.theodomart.energy.vending.repository.MeterSales;
import com.theodomart.energy.vending.service.EnergyReportService;
import com.theodomart.energy.vending.service.SalesTotals;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class EnergyReportServiceImpl implements EnergyReportService {

	private final EnergyPurchaseRepository purchases;

	private final MeterCreditEntryRepository entries;

	private final LedgerService ledger;

	public EnergyReportServiceImpl(EnergyPurchaseRepository purchases, MeterCreditEntryRepository entries,
			LedgerService ledger) {
		this.purchases = purchases;
		this.entries = entries;
		this.ledger = ledger;
	}

	@Override
	public Map<UUID, Long> consumedWh(Collection<UUID> meterIds, Instant from, Instant to) {
		return entries.sumConsumptionByMeter(meterIds, from, to)
			.stream()
			.collect(Collectors.toMap(MeterEnergy::meterId, MeterEnergy::wh));
	}

	@Override
	public Map<UUID, SalesTotals> sales(Collection<UUID> meterIds, Instant from, Instant to) {
		return purchases.sumByMeter(meterIds, from, to)
			.stream()
			.collect(Collectors.toMap(MeterSales::meterId, MeterSales::totals));
	}

	@Override
	public Map<UUID, Long> refundedByLandlordKobo(UUID landlordId, Collection<UUID> tenancyIds) {
		return ledger.refundedFrom(AccountRef.landlordRevenue(landlordId), CreditSettlementServiceImpl.REFERENCE_TYPE,
				tenancyIds);
	}

}
