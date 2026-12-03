package com.theodomart.energy.gateway.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceReading;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** How a simulated device measures consumption for the reading simulator (M6-02). */
class SimulatedDeviceReadingTest {

	private static final Instant T0 = Instant.parse("2026-12-03T19:00:00Z");

	private final SimulatedMeterGateway gateway = new SimulatedMeterGateway();

	private final UUID meter = UUID.randomUUID();

	@Test
	void theFirstReadingOnlyReportsTheStartingRegister() {
		gateway.adopt(meter, 52_000, RelayState.CLOSED);

		assertThat(gateway.measure(meter, 600, T0)).isEqualTo(new DeviceReading(52_000, 600, RelayState.CLOSED));
	}

	@Test
	void energyDrawnSinceTheLastReadingIsAddedToTheRegister() {
		gateway.adopt(meter, 52_000, RelayState.CLOSED);
		gateway.measure(meter, 600, T0);

		// 600 W for a minute is 10 Wh.
		assertThat(gateway.measure(meter, 600, T0.plus(Duration.ofMinutes(1))).registerWh()).isEqualTo(52_010);
	}

	@Test
	void smallLoadsAreNotRoundedAwayBetweenReadings() {
		gateway.adopt(meter, 0, RelayState.CLOSED);
		gateway.measure(meter, 100, T0);

		// 100 W for a minute is 1.67 Wh: whole watt-hours accumulate instead of being lost each reading.
		long register = 0;
		for (int minute = 1; minute <= 6; minute++) {
			register = gateway.measure(meter, 100, T0.plus(Duration.ofMinutes(minute))).registerWh();
		}
		assertThat(register).isEqualTo(10);
	}

	@Test
	void anOpenRelayDrawsNothing() {
		gateway.adopt(meter, 52_000, RelayState.OPEN);
		gateway.measure(meter, 1_200, T0);

		assertThat(gateway.measure(meter, 1_200, T0.plus(Duration.ofMinutes(30))))
			.isEqualTo(new DeviceReading(52_000, 0, RelayState.OPEN));
	}

	@Test
	void theRelayCommandDecidesWhetherTheNextMinuteCounts() {
		gateway.adopt(meter, 0, RelayState.CLOSED);
		MeterDevice device = new MeterDevice(meter, "SIMULATED", null);
		gateway.measure(meter, 600, T0);
		gateway.setRelay(device, RelayState.OPEN);
		gateway.measure(meter, 600, T0.plus(Duration.ofMinutes(1)));
		gateway.setRelay(device, RelayState.CLOSED);

		assertThat(gateway.measure(meter, 600, T0.plus(Duration.ofMinutes(2))).registerWh()).isEqualTo(10);
	}

	@Test
	void adoptingAKnownDeviceChangesNothing() {
		gateway.pushCredit(new MeterDevice(meter, "SIMULATED", null), Energy.ofWh(500), UUID.randomUUID());

		gateway.adopt(meter, 99_999, RelayState.OPEN);

		assertThat(gateway.state(meter)).contains(new DeviceState(500, RelayState.CLOSED));
		assertThat(gateway.measure(meter, 0, T0).registerWh()).isZero();
	}

	@Test
	void aReadingFromThePastAddsNothingAndKeepsTheLatestTime() {
		gateway.adopt(meter, 0, RelayState.CLOSED);
		gateway.measure(meter, 600, T0);

		assertThat(gateway.measure(meter, 600, T0.minus(Duration.ofMinutes(5))).registerWh()).isZero();
		assertThat(gateway.measure(meter, 600, T0.plus(Duration.ofMinutes(1))).registerWh()).isEqualTo(10);
	}

	@Test
	void negativeDemandIsRefused() {
		assertThatThrownBy(() -> gateway.measure(meter, -1, T0)).isInstanceOf(IllegalArgumentException.class);
	}

}
