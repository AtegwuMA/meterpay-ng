package com.theodomart.energy.vending.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import com.theodomart.energy.vending.service.CreditSettlementView;
import com.theodomart.energy.vending.service.MeterCreditService;
import com.theodomart.energy.vending.serviceImpl.CreditSettlementServiceImpl.Share;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CreditSettlementServiceImplTest {

	private final EnergyPurchaseRepository purchases = mock();

	private final LedgerService ledger = mock();

	private final MeterCreditService credits = mock();

	private final MeterService meters = mock();

	private final CreditSettlementServiceImpl service = new CreditSettlementServiceImpl(purchases, ledger, credits,
			meters);

	private final UUID tenancy = UUID.randomUUID();

	private final UUID tenant = UUID.randomUUID();

	private final UUID landlord = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	/** ₦2,000 for 8,103 Wh: VAT 13,953 kobo, fee 3,000, net 183,047. */
	private final EnergyPurchase older = purchase(13_953, 3_000, 183_047, 8_103);

	/** ₦1,000 for 4,051 Wh: VAT 6,977 kobo, fee 1,500, net 91,523. */
	private final EnergyPurchase newer = purchase(6_977, 1_500, 91_523, 4_051);

	@BeforeEach
	void aMeterThatReplacedNone() {
		when(meters.meterHistory(meter)).thenReturn(List.of(meter));
	}

	@Test
	void creditCarriedFromAReplacedMeterIsRefundedFromThePurchasesMadeOnIt() {
		UUID replaced = UUID.randomUUID();
		when(meters.meterHistory(meter)).thenReturn(List.of(replaced, meter));
		when(purchases.findByTenantIdAndMeterIdInOrderByCreatedAtDescIdDesc(tenant, List.of(replaced, meter)))
			.thenReturn(List.of(newer));

		assertThat(service.settle(command(4_051))).isEqualTo(new CreditSettlementView(100_000, 4_051));
	}

	@Test
	void theNewestPurchaseIsRefundedFirstAndInFull() {
		Share share = CreditSettlementServiceImpl.allocate(List.of(newer, older), 4_051);

		assertThat(share).isEqualTo(new Share(91_523, 6_977, 1_500, 4_051));
	}

	@Test
	void creditBeyondTheNewestReachesIntoTheOlderInProportionRoundedDown() {
		Share share = CreditSettlementServiceImpl.allocate(List.of(newer, older), 4_051 + 1_000);

		// 1,000 of 8,103 Wh of the older purchase: each share times 1000/8103, rounded down.
		assertThat(share).isEqualTo(new Share(91_523 + 22_590, 6_977 + 1_721, 1_500 + 370, 5_051));
	}

	@Test
	void creditBeyondAllPurchasesIsNotMoney() {
		Share share = CreditSettlementServiceImpl.allocate(List.of(newer), 10_000);

		assertThat(share.wh()).isEqualTo(4_051);
		assertThat(share.totalKobo()).isEqualTo(100_000);
	}

	@Test
	void theRefundPostsOneReversedEntryAndEmptiesTheMeter() {
		when(purchases.findByTenantIdAndMeterIdInOrderByCreatedAtDescIdDesc(tenant, List.of(meter)))
			.thenReturn(List.of(newer, older));

		CreditSettlementView result = service.settle(command(4_051));

		assertThat(result).isEqualTo(new CreditSettlementView(100_000, 4_051));
		verify(credits).apply(new CreditChangeCommand(meter, CreditEntryType.ADJUSTMENT, Energy.ofWh(-4_051), tenancy));
		ArgumentCaptor<JournalEntryCommand> entry = ArgumentCaptor.forClass(JournalEntryCommand.class);
		verify(ledger).post(entry.capture());
		assertThat(entry.getValue().type()).isEqualTo(EntryType.REFUND);
		assertThat(entry.getValue().idempotencyKey()).isEqualTo("tenancy-end:" + tenancy);
		assertThat(entry.getValue().referenceId()).isEqualTo(tenancy);
		assertThat(entry.getValue().lines()).containsExactly(
				PostingLine.credit(AccountRef.tenantWallet(tenant), Money.ofKobo(100_000)),
				PostingLine.debit(AccountRef.vatPayable(), Money.ofKobo(6_977)),
				PostingLine.debit(AccountRef.platformFeeRevenue(), Money.ofKobo(1_500)),
				PostingLine.debit(AccountRef.landlordRevenue(landlord), Money.ofKobo(91_523)));
	}

	@Test
	void sharesThatRoundToNothingAreLeftOut() {
		EnergyPurchase small = purchase(0, 0, 10_000, 40);
		when(purchases.findByTenantIdAndMeterIdInOrderByCreatedAtDescIdDesc(tenant, List.of(meter))).thenReturn(List.of(small));

		service.settle(command(4));

		ArgumentCaptor<JournalEntryCommand> entry = ArgumentCaptor.forClass(JournalEntryCommand.class);
		verify(ledger).post(entry.capture());
		assertThat(entry.getValue().lines()).containsExactly(
				PostingLine.credit(AccountRef.tenantWallet(tenant), Money.ofKobo(1_000)),
				PostingLine.debit(AccountRef.landlordRevenue(landlord), Money.ofKobo(1_000)));
	}

	@Test
	void creditOnlyFromAnAdjustmentIsRemovedWithoutARefund() {
		when(purchases.findByTenantIdAndMeterIdInOrderByCreatedAtDescIdDesc(tenant, List.of(meter))).thenReturn(List.of());

		assertThat(service.settle(command(500))).isEqualTo(new CreditSettlementView(0, 0));
		verify(credits).apply(new CreditChangeCommand(meter, CreditEntryType.ADJUSTMENT, Energy.ofWh(-500), tenancy));
		verify(ledger, never()).post(any());
	}

	@Test
	void unpaidConsumptionIsWrittenOffAndNothingIsRefunded() {
		assertThat(service.settle(command(-120))).isEqualTo(new CreditSettlementView(0, 0));

		verify(credits).apply(new CreditChangeCommand(meter, CreditEntryType.ADJUSTMENT, Energy.ofWh(120), tenancy));
		verifyNoInteractions(ledger, purchases);
	}

	@Test
	void aMeterAlreadyAtZeroNeedsNothing() {
		assertThat(service.settle(command(0))).isEqualTo(new CreditSettlementView(0, 0));

		verifyNoInteractions(ledger, purchases, credits);
	}

	private CreditSettlementCommand command(long creditWh) {
		return new CreditSettlementCommand(tenancy, tenant, landlord, meter, creditWh);
	}

	private static EnergyPurchase purchase(long vat, long fee, long net, long wh) {
		EnergyPurchase purchase = mock();
		when(purchase.getVatKobo()).thenReturn(vat);
		when(purchase.getFeeKobo()).thenReturn(fee);
		when(purchase.getNetKobo()).thenReturn(net);
		when(purchase.getEnergyWh()).thenReturn(wh);
		return purchase;
	}

}
