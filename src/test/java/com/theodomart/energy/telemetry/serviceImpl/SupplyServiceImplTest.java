package com.theodomart.energy.telemetry.serviceImpl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.meter.service.MeterDeviceView;
import com.theodomart.energy.meter.service.MeterService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class SupplyServiceImplTest {

	private final MeterService meters = mock();

	private final MeterGateway gateway = mock();

	private final SupplyServiceImpl service = new SupplyServiceImpl(meters, gateway);

	private final UUID meter = UUID.randomUUID();

	private final MeterDevice device = new MeterDevice(meter, "SIMULATED", null);

	@Test
	void aCutOffMeterHasItsRelayOpened() {
		meterIs("CUTOFF", "CUTOFF");

		service.cutOff(meter);

		verify(gateway).setRelay(device, RelayState.OPEN);
		verify(gateway, never()).setRelay(device, RelayState.CLOSED);
	}

	@Test
	void aSuspendedMeterOutOfCreditHasItsRelayOpenedAndStaysSuspended() {
		MeterDeviceView suspendedWithoutCredit = new MeterDeviceView(meter, "SIMULATED", null, "SUSPENDED", false);
		when(meters.device(meter)).thenReturn(suspendedWithoutCredit);

		service.cutOff(meter);

		verify(gateway).setRelay(device, RelayState.OPEN);
		verify(gateway, never()).setRelay(device, RelayState.CLOSED);
	}

	@Test
	void aSuspendedMeterWithCreditKeepsItsPower() {
		when(meters.device(meter)).thenReturn(new MeterDeviceView(meter, "SIMULATED", null, "SUSPENDED", true));

		service.cutOff(meter);

		verifyNoInteractions(gateway);
	}

	@Test
	void aDecommissionedMeterIsLeftAlone() {
		meterIs("DECOMMISSIONED");

		service.cutOff(meter);

		verifyNoInteractions(gateway);
	}

	@Test
	void aMeterRestoredBeforeTheEventArrivedIsLeftAlone() {
		meterIs("ACTIVE");

		service.cutOff(meter);

		verifyNoInteractions(gateway);
	}

	@Test
	void aMeterRestoredWhileTheRelayWasOpeningHasItClosedAgain() {
		meterIs("CUTOFF", "ACTIVE");

		service.cutOff(meter);

		InOrder order = inOrder(gateway);
		order.verify(gateway).setRelay(device, RelayState.OPEN);
		order.verify(gateway).setRelay(device, RelayState.CLOSED);
	}

	@Test
	void aMeterDecommissionedWhileTheRelayWasOpeningStaysOpen() {
		meterIs("CUTOFF", "DECOMMISSIONED");

		service.cutOff(meter);

		verify(gateway).setRelay(device, RelayState.OPEN);
		verify(gateway, never()).setRelay(device, RelayState.CLOSED);
	}

	@Test
	void aDeviceFailureIsLeftToTheConsumersRetry() {
		meterIs("CUTOFF");
		doThrow(new IllegalStateException("device busy")).when(gateway).setRelay(any(), any());

		assertThatThrownBy(() -> service.cutOff(meter)).hasMessage("device busy");
	}

	private void meterIs(String first, String... then) {
		MeterDeviceView[] later = new MeterDeviceView[then.length];
		for (int i = 0; i < then.length; i++) {
			later[i] = view(then[i]);
		}
		when(meters.device(meter)).thenReturn(view(first), later);
	}

	private MeterDeviceView view(String status) {
		return new MeterDeviceView(meter, "SIMULATED", null, status,
				!"CUTOFF".equals(status) && !"DECOMMISSIONED".equals(status));
	}

}
