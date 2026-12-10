package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.meter.service.MeterDeviceView;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.telemetry.config.SettlementProperties;
import com.theodomart.energy.telemetry.event.MeterSettled;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository;
import com.theodomart.energy.telemetry.repository.MeterSettlementRepository.Pending;
import com.theodomart.energy.vending.service.CreditSettlementCommand;
import com.theodomart.energy.vending.service.CreditSettlementService;
import com.theodomart.energy.vending.service.CreditSettlementView;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class SettlementServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

	private static final Instant ENDED = NOW.minus(Duration.ofHours(1));

	private final MeterSettlementRepository settlements = mock();

	private final MeterService meters = mock();

	private final CreditSettlementService credits = mock();

	private final MeterGateway gateway = mock();

	private final OutboxWriter outbox = mock();

	private final PlatformTransactionManager transactionManager = mock();

	private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

	private final AuditService audit = mock();

	private final SettlementServiceImpl service = new SettlementServiceImpl(settlements, meters, credits, gateway, outbox,
			new SettlementProperties(Duration.ofHours(6), Duration.ofMinutes(5)), audit, transactionManager,
			Clock.fixed(NOW, ZoneOffset.UTC), registry);

	private final UUID tenancy = UUID.randomUUID();

	private final UUID unit = UUID.randomUUID();

	private final UUID tenant = UUID.randomUUID();

	private final UUID landlord = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	private final Pending pending = new Pending(tenancy, meter, tenant, landlord, ENDED);

	@BeforeEach
	void transactionsAndAMeter() {
		when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
		when(meters.findOnUnit(unit)).thenReturn(Optional.of(meterView("ACTIVE", 3_000)));
		when(meters.lockForSettlement(meter)).thenReturn(meterView("ACTIVE", 3_000));
		when(meters.device(meter)).thenReturn(new MeterDeviceView(meter, "SIMULATED", null, "ACTIVE", true));
		when(credits.settle(any())).thenReturn(new CreditSettlementView(70_000, 3_000));
	}

	@Test
	void beginningRecordsTheSettlementAndOpensTheRelay() {
		when(settlements.insertIfAbsent(tenancy, meter, tenant, landlord, ENDED, NOW)).thenReturn(true);

		service.begin(tenancy, unit, tenant, landlord, ENDED);

		verify(gateway).setRelay(new MeterDevice(meter, "SIMULATED", null), RelayState.OPEN);
		verifyNoInteractions(credits);
	}

	@Test
	void aRepeatOfAPendingSettlementOpensTheRelayAgain() {
		when(settlements.statusOf(tenancy)).thenReturn(Optional.of("PENDING"));

		service.begin(tenancy, unit, tenant, landlord, ENDED);

		verify(gateway).setRelay(any(), eq(RelayState.OPEN));
	}

	@Test
	void aRepeatOfASettledTenancyDoesNothing() {
		when(settlements.statusOf(tenancy)).thenReturn(Optional.of("SETTLED"));

		service.begin(tenancy, unit, tenant, landlord, ENDED);

		verifyNoInteractions(gateway, credits);
	}

	@Test
	void aUnitWithoutAMeterHasNothingToSettle() {
		when(meters.findOnUnit(unit)).thenReturn(Optional.empty());

		service.begin(tenancy, unit, tenant, landlord, ENDED);

		verify(settlements, never()).insertIfAbsent(any(), any(), any(), any(), any(), any());
		verifyNoInteractions(gateway);
	}

	@Test
	void aMeterReplacedWhileItsTenancyEndedIsSettledOnTheNewOne() {
		UUID replacement = UUID.randomUUID();
		when(meters.findOnUnit(unit)).thenReturn(Optional.of(meterView("ACTIVE", 3_000)),
				Optional.of(meterView(replacement, "PROVISIONED", 3_000)));
		when(meters.lockForSettlement(meter)).thenReturn(meterView("DECOMMISSIONED", 0));
		when(meters.lockForSettlement(replacement)).thenReturn(meterView(replacement, "PROVISIONED", 3_000));
		when(meters.device(replacement))
			.thenReturn(new MeterDeviceView(replacement, "SIMULATED", null, "PROVISIONED", true));
		when(settlements.insertIfAbsent(tenancy, replacement, tenant, landlord, ENDED, NOW)).thenReturn(true);

		service.begin(tenancy, unit, tenant, landlord, ENDED);

		verify(settlements, never()).insertIfAbsent(any(), eq(meter), any(), any(), any(), any());
		verify(gateway).setRelay(new MeterDevice(replacement, "SIMULATED", null), RelayState.OPEN);
	}

	@Test
	void aDecommissionedMeterGetsNoRelayCommand() {
		when(settlements.insertIfAbsent(tenancy, meter, tenant, landlord, ENDED, NOW)).thenReturn(true);
		when(meters.device(meter)).thenReturn(new MeterDeviceView(meter, "SIMULATED", null, "DECOMMISSIONED", false));

		service.begin(tenancy, unit, tenant, landlord, ENDED);

		verifyNoInteractions(gateway);
	}

	@Test
	void aReadingWithTheRelayOpenSettlesFromTheMetersCredit() {
		when(settlements.lockPendingForMeter(meter)).thenReturn(Optional.of(pending));

		service.settleIfFinal(reading(ENDED.minusSeconds(10), false));

		InOrder order = inOrder(credits, meters, settlements);
		order.verify(credits).settle(new CreditSettlementCommand(tenancy, tenant, landlord, meter, 3_000));
		order.verify(meters).checkCreditThresholds(meter, Energy.ZERO);
		order.verify(settlements).markSettled(tenancy, "READING", 70_000, 3_000, NOW);
		verify(outbox).write(new MeterSettled(meter, tenancy, "READING", 70_000, 3_000, ENDED, NOW));
		verify(audit).record(new AuditRecord(null, "TENANCY_SETTLED", "TENANCY", tenancy, Map.of("meterId", meter,
				"tenantId", tenant, "settledFrom", "READING", "refundKobo", 70_000L, "refundedWh", 3_000L)));
		assertThat(registry.get("meterpay.settlements").tag("from", "READING").counter().count()).isEqualTo(1);
	}

	@Test
	void aReadingTakenAfterTheEndSettlesEvenWithTheRelayClosed() {
		when(settlements.lockPendingForMeter(meter)).thenReturn(Optional.of(pending));

		service.settleIfFinal(reading(ENDED.plusSeconds(1), true));

		verify(settlements).markSettled(eq(tenancy), eq("READING"), anyLong(), anyLong(), eq(NOW));
	}

	@Test
	void anEarlierReadingWithTheRelayStillClosedIsNotFinal() {
		when(settlements.lockPendingForMeter(meter)).thenReturn(Optional.of(pending));

		service.settleIfFinal(reading(ENDED, true));

		verifyNoInteractions(credits);
		verify(settlements, never()).markSettled(any(), anyString(), anyLong(), anyLong(), any());
		verifyNoInteractions(outbox);
	}

	@Test
	void aMeterWithNothingPendingIsLeftAlone() {
		when(settlements.lockPendingForMeter(meter)).thenReturn(Optional.empty());

		service.settleIfFinal(reading(ENDED.plusSeconds(60), false));

		verifyNoInteractions(credits);
	}

	@Test
	void overdueSettlementsAreSettledOnTheLastKnownReadingEachInItsOwnTurn() {
		Pending other = new Pending(UUID.randomUUID(), UUID.randomUUID(), tenant, landlord, ENDED.minusSeconds(60));
		when(settlements.findPendingEndedBefore(NOW.minus(Duration.ofHours(6)))).thenReturn(List.of(other, pending));
		when(meters.lockForSettlement(other.meterId())).thenThrow(new IllegalStateException("meter busy"));
		when(settlements.lockPending(tenancy)).thenReturn(Optional.of(pending));

		assertThat(service.settleOverdue()).isEqualTo(1);

		verify(settlements).markSettled(tenancy, "TIMEOUT", 70_000, 3_000, NOW);
		verify(outbox).write(new MeterSettled(meter, tenancy, "TIMEOUT", 70_000, 3_000, ENDED, NOW));
		verify(settlements, never()).markSettled(eq(other.tenancyId()), anyString(), anyLong(), anyLong(), any());
	}

	@Test
	void anOverdueSettlementSettledByAReadingMeanwhileIsSkipped() {
		when(settlements.findPendingEndedBefore(any())).thenReturn(List.of(pending));
		when(settlements.lockPending(tenancy)).thenReturn(Optional.empty());

		assertThat(service.settleOverdue()).isZero();
		verifyNoInteractions(credits);
	}

	private MeterReading reading(Instant readAt, boolean relayClosed) {
		return new MeterReading(meter, 52_000, 2_300, 0, relayClosed, readAt);
	}

	private MeterView meterView(String status, long creditWh) {
		return meterView(meter, status, creditWh);
	}

	private MeterView meterView(UUID id, String status, long creditWh) {
		return new MeterView(id, "SIM-1", "SIMULATED", unit, status, 52_000, ENDED, creditWh, 0, ENDED);
	}

}
