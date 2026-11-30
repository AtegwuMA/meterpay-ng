package com.theodomart.energy.vending.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.error.IdempotencyConflictException;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.vending.domain.MeterCreditEntry;
import com.theodomart.energy.vending.repository.MeterCreditEntryRepository;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.CreditEntryView;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MeterCreditServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-11-22T09:00:00.123456789Z");

	private final MeterCreditEntryRepository entries = mock();

	private final MeterService meters = mock();

	private final MeterCreditServiceImpl credits = new MeterCreditServiceImpl(entries, meters,
			Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID meter = UUID.randomUUID();

	private final UUID purchase = UUID.randomUUID();

	@Test
	void aChangeIsRecordedWithTheBalanceItLeavesThenApplied() {
		when(meters.creditBalance(meter)).thenReturn(Energy.ofWh(2_000));
		when(entries.insertIfAbsent(any(), any(), any(), anyLong(), anyLong(), any(), any())).thenReturn(1);
		when(meters.changeCredit(meter, Energy.ofWh(5_000))).thenReturn(Energy.ofWh(7_000));

		CreditEntryView entry = credits.apply(purchase(5_000));

		assertThat(entry.balanceAfterWh()).isEqualTo(7_000);
		assertThat(entry.deltaWh()).isEqualTo(5_000);
		assertThat(entry.type()).isEqualTo("PURCHASE");
		assertThat(entry.createdAt()).isEqualTo(Instant.parse("2026-11-22T09:00:00.123456Z"));
		verify(entries).insertIfAbsent(eq(entry.entryId()), eq(meter), eq("PURCHASE"), eq(5_000L), eq(7_000L),
				eq(purchase), eq(entry.createdAt()));
	}

	@Test
	void theSameReferenceAgainChangesNothingAndReturnsTheFirstEntry() {
		when(meters.creditBalance(meter)).thenReturn(Energy.ofWh(7_000));
		MeterCreditEntry first = recorded(meter, 5_000);

		CreditEntryView again = credits.apply(purchase(5_000));

		assertThat(again.entryId()).isEqualTo(first.getId());
		verify(meters, never()).changeCredit(any(), any());
	}

	@Test
	void theSameReferenceForAnotherAmountIsRefused() {
		when(meters.creditBalance(meter)).thenReturn(Energy.ofWh(7_000));
		recorded(meter, 5_000);

		assertThatThrownBy(() -> credits.apply(purchase(9_000))).isInstanceOf(IdempotencyConflictException.class);
		verify(meters, never()).changeCredit(any(), any());
	}

	@Test
	void theSameReferenceForAnotherMeterIsRefused() {
		when(meters.creditBalance(meter)).thenReturn(Energy.ofWh(7_000));
		recorded(UUID.randomUUID(), 5_000);

		assertThatThrownBy(() -> credits.apply(purchase(5_000))).isInstanceOf(IdempotencyConflictException.class);
	}

	@Test
	void aBalanceThatMovedUnderneathStopsTheChange() {
		when(meters.creditBalance(meter)).thenReturn(Energy.ofWh(2_000));
		when(entries.insertIfAbsent(any(), any(), anyString(), anyLong(), anyLong(), any(), any())).thenReturn(1);
		when(meters.changeCredit(meter, Energy.ofWh(5_000))).thenReturn(Energy.ofWh(9_999));

		assertThatThrownBy(() -> credits.apply(purchase(5_000))).isInstanceOf(IllegalStateException.class);
	}

	@ParameterizedTest
	@CsvSource({ "PURCHASE, 1, true", "PURCHASE, 0, false", "PURCHASE, -1, false", "CONSUMPTION, -1, true",
			"CONSUMPTION, 0, false", "CONSUMPTION, 1, false", "ADJUSTMENT, 1, true", "ADJUSTMENT, -1, true",
			"ADJUSTMENT, 0, false" })
	void eachTypeMovesCreditOneWay(CreditEntryType type, long deltaWh, boolean allowed) {
		assertThat(type.allows(deltaWh)).isEqualTo(allowed);
		if (allowed) {
			assertThat(new CreditChangeCommand(meter, type, Energy.ofWh(deltaWh), purchase).delta().wh())
				.isEqualTo(deltaWh);
		}
		else {
			assertThatThrownBy(() -> new CreditChangeCommand(meter, type, Energy.ofWh(deltaWh), purchase))
				.isInstanceOf(IllegalArgumentException.class);
		}
	}

	private CreditChangeCommand purchase(long wh) {
		return new CreditChangeCommand(meter, CreditEntryType.PURCHASE, Energy.ofWh(wh), purchase);
	}

	private MeterCreditEntry recorded(UUID meterId, long deltaWh) {
		MeterCreditEntry entry = mock();
		when(entry.getId()).thenReturn(UUID.randomUUID());
		when(entry.getMeterId()).thenReturn(meterId);
		when(entry.getType()).thenReturn(CreditEntryType.PURCHASE);
		when(entry.getDeltaWh()).thenReturn(deltaWh);
		when(entries.insertIfAbsent(any(), any(), anyString(), anyLong(), anyLong(), any(), any())).thenReturn(0);
		when(entries.findByTypeAndReferenceId(CreditEntryType.PURCHASE, purchase)).thenReturn(Optional.of(entry));
		return entry;
	}

}
