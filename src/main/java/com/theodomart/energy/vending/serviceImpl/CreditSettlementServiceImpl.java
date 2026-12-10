package com.theodomart.energy.vending.serviceImpl;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.ledger.service.AccountRef;
import com.theodomart.energy.ledger.service.EntryType;
import com.theodomart.energy.ledger.service.JournalEntryCommand;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.ledger.service.PostingLine;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.vending.domain.EnergyPurchase;
import com.theodomart.energy.vending.repository.EnergyPurchaseRepository;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.CreditSettlementCommand;
import com.theodomart.energy.vending.service.CreditSettlementService;
import com.theodomart.energy.vending.service.CreditSettlementView;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CreditSettlementServiceImpl implements CreditSettlementService {

	static final String REFERENCE_TYPE = "TENANCY";

	private static final Logger log = LoggerFactory.getLogger(CreditSettlementServiceImpl.class);

	private final EnergyPurchaseRepository purchases;

	private final LedgerService ledger;

	private final MeterCreditService credits;

	private final MeterService meters;

	public CreditSettlementServiceImpl(EnergyPurchaseRepository purchases, LedgerService ledger,
			MeterCreditService credits, MeterService meters) {
		this.purchases = purchases;
		this.ledger = ledger;
		this.credits = credits;
		this.meters = meters;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public CreditSettlementView settle(CreditSettlementCommand command) {
		long creditWh = command.creditWh();
		if (creditWh == 0) {
			return new CreditSettlementView(0, 0);
		}
		// The tenancy is the reference: with the type it is unique, so a repeat changes nothing.
		credits.apply(new CreditChangeCommand(command.meterId(), CreditEntryType.ADJUSTMENT, Energy.ofWh(-creditWh),
				command.tenancyId()));
		if (creditWh < 0) {
			log.warn("Unpaid consumption written off at tenancy end: tenancyId={} meterId={} wh={}",
					command.tenancyId(), command.meterId(), -creditWh);
			return new CreditSettlementView(0, 0);
		}

		// Credit carried over from a replaced meter was bought on that meter (M7-07).
		Share share = allocate(purchases.findByTenantIdAndMeterIdInOrderByCreatedAtDescIdDesc(command.tenantId(),
				meters.meterHistory(command.meterId())), creditWh);
		if (share.totalKobo() > 0) {
			ledger.post(journalEntry(command, share));
		}
		log.info("Unused credit refunded at tenancy end: tenancyId={} meterId={} creditWh={} refundedWh={} kobo={}",
				command.tenancyId(), command.meterId(), creditWh, share.wh(), share.totalKobo());
		return new CreditSettlementView(share.totalKobo(), share.wh());
	}

	/**
	 * Newest purchase first: the credit left is what was bought last, so it is refunded at the prices it was bought
	 * at. Each share is rounded down, so the refund never exceeds what was paid for the energy returned.
	 */
	static Share allocate(List<EnergyPurchase> newestFirst, long creditWh) {
		long left = creditWh;
		long net = 0;
		long vat = 0;
		long fee = 0;
		long wh = 0;
		for (EnergyPurchase purchase : newestFirst) {
			if (left <= 0) {
				break;
			}
			long energy = purchase.getEnergyWh();
			long take = Math.min(left, energy);
			net += Math.multiplyExact(purchase.getNetKobo(), take) / energy;
			vat += Math.multiplyExact(purchase.getVatKobo(), take) / energy;
			fee += Math.multiplyExact(purchase.getFeeKobo(), take) / energy;
			wh += take;
			left -= take;
		}
		return new Share(net, vat, fee, wh);
	}

	/** The purchase entry reversed for the refunded part. Shares that round to 0 are left out, as in a purchase. */
	static JournalEntryCommand journalEntry(CreditSettlementCommand command, Share share) {
		List<PostingLine> lines = new ArrayList<>(4);
		lines.add(PostingLine.credit(AccountRef.tenantWallet(command.tenantId()), Money.ofKobo(share.totalKobo())));
		if (share.vatKobo() > 0) {
			lines.add(PostingLine.debit(AccountRef.vatPayable(), Money.ofKobo(share.vatKobo())));
		}
		if (share.feeKobo() > 0) {
			lines.add(PostingLine.debit(AccountRef.platformFeeRevenue(), Money.ofKobo(share.feeKobo())));
		}
		if (share.netKobo() > 0) {
			lines.add(PostingLine.debit(AccountRef.landlordRevenue(command.landlordId()), Money.ofKobo(share.netKobo())));
		}
		return new JournalEntryCommand(EntryType.REFUND, "tenancy-end:" + command.tenancyId(), REFERENCE_TYPE,
				command.tenancyId(), "Unused credit refunded at tenancy end", lines);
	}

	record Share(long netKobo, long vatKobo, long feeKobo, long wh) {

		long totalKobo() {
			return netKobo + vatKobo + feeKobo;
		}

	}

}
