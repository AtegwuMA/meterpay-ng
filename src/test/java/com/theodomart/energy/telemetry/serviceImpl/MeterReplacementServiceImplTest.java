package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.common.error.IllegalStateTransitionException;
import com.theodomart.energy.meter.service.MeterReplacement;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.config.ReplacementProperties;
import com.theodomart.energy.telemetry.event.MeterReplaced;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository.Pending;
import com.theodomart.energy.telemetry.service.MeterReplacementView;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class MeterReplacementServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

	private static final Instant JUST_NOW = NOW.minusSeconds(60);

	private final MeterService meters = mock();

	private final MeterCreditService credits = mock();

	private final MeterSettlementRepository settlements = mock();

	private final OutboxWriter outbox = mock();

	private final AuditService audit = mock();

	private final MeterReplacementServiceImpl service = new MeterReplacementServiceImpl(meters, credits, settlements,
			outbox, audit, new ReplacementProperties(Duration.ofHours(1)), Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID landlord = UUID.randomUUID();

	private final UUID unit = UUID.randomUUID();

	private final UUID old = UUID.randomUUID();

	private final UUID replacement = UUID.randomUUID();

	private final RegisterMeterCommand command = new RegisterMeterCommand("SIM-NEW", "SIMULATED", null, null);

	@Test
	void creditMovesWithTwoEntriesThatCancelOutAndTheAuditComesLast() {
		MeterView loaded = replacedWith(7_103, JUST_NOW);

		MeterReplacementView view = service.replace(landlord, old, command);

		assertThat(view).isEqualTo(new MeterReplacementView(old, loaded, 7_103, false, JUST_NOW));
		InOrder order = inOrder(credits, outbox, audit);
		order.verify(credits)
			.apply(new CreditChangeCommand(old, CreditEntryType.ADJUSTMENT, Energy.ofWh(-7_103), replacement));
		order.verify(credits)
			.apply(new CreditChangeCommand(replacement, CreditEntryType.ADJUSTMENT, Energy.ofWh(7_103), old));
		order.verify(outbox).write(new MeterReplaced(old, replacement, unit, 7_103, false, JUST_NOW, NOW));
		order.verify(audit)
			.record(new AuditRecord(landlord, "METER_REPLACED", "METER", old,
					Map.of("replacementMeterId", replacement, "serialNumber", "SIM-NEW", "gatewayType", "SIMULATED",
							"lastRegisterWh", 52_000L, "creditMovedWh", 7_103L, "unbilledGap", false, "unbilledSince",
							JUST_NOW.toString())));
	}

	@Test
	void aDebtMovesToTheNewMeterToo() {
		replacedWith(-120, JUST_NOW);

		service.replace(landlord, old, command);

		verify(credits).apply(new CreditChangeCommand(old, CreditEntryType.ADJUSTMENT, Energy.ofWh(120), replacement));
		verify(credits).apply(new CreditChangeCommand(replacement, CreditEntryType.ADJUSTMENT, Energy.ofWh(-120), old));
	}

	@Test
	void noCreditMeansNoEntries() {
		replacedWith(0, JUST_NOW);

		assertThat(service.replace(landlord, old, command).creditMovedWh()).isZero();

		verifyNoInteractions(credits);
		verify(audit).record(any());
	}

	@Test
	void aMeterSilentForLongerThanTheThresholdLeavesAnUnbilledGap() {
		Instant longAgo = NOW.minus(Duration.ofHours(1)).minusMillis(1);
		replacedWith(500, longAgo);

		assertThat(service.replace(landlord, old, command).unbilledGap()).isTrue();

		verify(outbox).write(new MeterReplaced(old, replacement, unit, 500, true, longAgo, NOW));
	}

	@Test
	void silenceOfExactlyTheThresholdIsNoGap() {
		replacedWith(500, NOW.minus(Duration.ofHours(1)));

		assertThat(service.replace(landlord, old, command).unbilledGap()).isFalse();
	}

	@Test
	void aMeterStillBeingSettledIsRefusedBeforeAnyCreditMoves() {
		replacedWith(500, JUST_NOW);
		when(settlements.lockPendingForMeter(old)).thenReturn(
				Optional.of(new Pending(UUID.randomUUID(), old, UUID.randomUUID(), landlord, NOW.minusSeconds(600))));

		assertThatThrownBy(() -> service.replace(landlord, old, command))
			.isInstanceOf(IllegalStateTransitionException.class)
			.hasMessageContaining("still being settled");

		verifyNoInteractions(credits, outbox, audit);
	}

	private MeterView replacedWith(long creditWh, Instant unbilledSince) {
		when(meters.replace(landlord, old, command)).thenReturn(new MeterReplacement(
				view(old, "SIM-OLD", "DECOMMISSIONED", 52_000, unbilledSince, creditWh), unbilledSince,
				view(replacement, "SIM-NEW", "PROVISIONED", 0, null, 0)));
		MeterView loaded = view(replacement, "SIM-NEW", "PROVISIONED", 0, null, creditWh);
		when(meters.get(new CurrentUser(landlord, Role.LANDLORD), replacement)).thenReturn(loaded);
		return loaded;
	}

	private MeterView view(UUID id, String serial, String status, long registerWh, Instant readAt, long creditWh) {
		return new MeterView(id, serial, "SIMULATED", unit, status, registerWh, readAt, creditWh, 0, NOW);
	}

}
