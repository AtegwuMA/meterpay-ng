package com.theodomart.energy.vending.serviceImpl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.meter.service.MeterDeviceView;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.vending.domain.EnergyPurchase;
import com.theodomart.energy.vending.domain.PurchaseStatus;
import com.theodomart.energy.vending.repository.EnergyPurchaseRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class CreditPushServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");

	private final EnergyPurchaseRepository purchases = mock();

	private final MeterService meters = mock();

	private final MeterGateway gateway = mock();

	private final PlatformTransactionManager transactionManager = mock();

	private final CreditPushServiceImpl service = new CreditPushServiceImpl(purchases, meters, gateway,
			transactionManager, Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID purchaseId = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	private final MeterDevice device = new MeterDevice(meter, "SIMULATED", null);

	private final EnergyPurchase purchase = mock();

	@BeforeEach
	void aPendingPurchase() {
		when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
		when(purchase.getId()).thenReturn(purchaseId);
		when(purchase.getMeterId()).thenReturn(meter);
		when(purchase.getEnergyWh()).thenReturn(8_103L);
		when(purchase.getStatus()).thenReturn(PurchaseStatus.CREDIT_PUSH_PENDING);
		when(purchase.markCreditPushed(NOW)).thenReturn(true);
		when(purchases.findById(purchaseId)).thenReturn(Optional.of(purchase));
		meterIs("ACTIVE");
	}

	@Test
	void theCreditIsPushedThenThePurchaseMarked() {
		service.push(purchaseId, false);

		InOrder order = inOrder(gateway, purchase, purchases);
		order.verify(gateway).pushCredit(device, Energy.ofWh(8_103), purchaseId);
		order.verify(purchase).markCreditPushed(NOW);
		order.verify(purchases).saveAndFlush(purchase);
		verify(gateway, never()).setRelay(any(), any());
	}

	@Test
	void aMeterThePurchaseBroughtBackHasItsRelayClosedAfterTheCredit() {
		service.push(purchaseId, true);

		InOrder order = inOrder(gateway);
		order.verify(gateway).pushCredit(device, Energy.ofWh(8_103), purchaseId);
		order.verify(gateway).setRelay(device, RelayState.CLOSED);
	}

	@Test
	void aMeterCutOffAgainSinceKeepsItsRelayOpen() {
		meterIs("CUTOFF");

		service.push(purchaseId, true);

		verify(gateway).pushCredit(device, Energy.ofWh(8_103), purchaseId);
		verify(gateway, never()).setRelay(any(), any());
	}

	@Test
	void aMeterCutOffAgainWhileBeingRestoredHasItsRelayOpenedAgain() {
		when(meters.device(meter)).thenReturn(view("ACTIVE"), view("CUTOFF"));

		service.push(purchaseId, true);

		InOrder order = inOrder(gateway, purchase);
		order.verify(gateway).setRelay(device, RelayState.CLOSED);
		order.verify(gateway).setRelay(device, RelayState.OPEN);
		order.verify(purchase).markCreditPushed(NOW);
	}

	@Test
	void anAlreadyPushedPurchaseIsSkipped() {
		when(purchase.getStatus()).thenReturn(PurchaseStatus.CREDIT_PUSHED);

		service.push(purchaseId, true);

		verifyNoInteractions(gateway, meters);
		verify(purchases, never()).saveAndFlush(any());
	}

	@Test
	void aDecommissionedMeterIsNotPushedOrMarked() {
		meterIs("DECOMMISSIONED");

		service.push(purchaseId, false);

		verifyNoInteractions(gateway);
		verify(purchase, never()).markCreditPushed(any());
	}

	@Test
	void aFailedPushLeavesThePurchasePendingForTheRetry() {
		doThrow(new IllegalStateException("device busy")).when(gateway).pushCredit(any(), any(), any());

		assertThatThrownBy(() -> service.push(purchaseId, true)).hasMessage("device busy");
		verify(gateway, never()).setRelay(any(), any());
		verify(purchase, never()).markCreditPushed(any());
	}

	@Test
	void aRepeatThatLostTheRaceToMarkSavesNothing() {
		when(purchase.markCreditPushed(NOW)).thenReturn(false);

		service.push(purchaseId, false);

		verify(purchases, never()).saveAndFlush(any());
	}

	@Test
	void anUnknownPurchaseIsNotFound() {
		when(purchases.findById(purchaseId)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.push(purchaseId, false)).isInstanceOf(ResourceNotFoundException.class);
		verifyNoInteractions(gateway);
	}

	private void meterIs(String status) {
		when(meters.device(meter)).thenReturn(view(status));
	}

	private MeterDeviceView view(String status) {
		return new MeterDeviceView(meter, "SIMULATED", null, status,
				!"CUTOFF".equals(status) && !"DECOMMISSIONED".equals(status));
	}

}
