package com.theodomart.energy.gateway.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class SimulatedMeterGatewayTest {

	private final SimulatedMeterGateway gateway = new SimulatedMeterGateway();

	private final UUID meter = UUID.randomUUID();

	private final MeterDevice device = new MeterDevice(meter, "SIMULATED", null);

	@Test
	void aMeterNeverCommandedHasNoState() {
		assertThat(gateway.state(meter)).isEmpty();
	}

	@Test
	void pushedCreditAddsToTheDevicesRegister() {
		gateway.pushCredit(device, Energy.ofWh(8_103), UUID.randomUUID());
		gateway.pushCredit(device, Energy.ofWh(405), UUID.randomUUID());

		assertThat(gateway.state(meter)).contains(new DeviceState(8_508, RelayState.CLOSED));
	}

	@Test
	void aRetriedPushIsAppliedOnce() {
		UUID purchase = UUID.randomUUID();

		gateway.pushCredit(device, Energy.ofWh(8_103), purchase);
		gateway.pushCredit(device, Energy.ofWh(8_103), purchase);

		assertThat(gateway.state(meter)).contains(new DeviceState(8_103, RelayState.CLOSED));
	}

	@Test
	void devicesAreIndependent() {
		UUID other = UUID.randomUUID();
		UUID purchase = UUID.randomUUID();

		gateway.pushCredit(device, Energy.ofWh(100), purchase);
		gateway.pushCredit(new MeterDevice(other, "SIMULATED", null), Energy.ofWh(200), purchase);
		gateway.setRelay(device, RelayState.OPEN);

		assertThat(gateway.state(meter)).contains(new DeviceState(100, RelayState.OPEN));
		assertThat(gateway.state(other)).contains(new DeviceState(200, RelayState.CLOSED));
	}

	@Test
	void theRelayOpensAndClosesAndRepeatingIsHarmless() {
		gateway.setRelay(device, RelayState.OPEN);
		gateway.setRelay(device, RelayState.OPEN);
		assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.OPEN);

		gateway.setRelay(device, RelayState.CLOSED);
		assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.CLOSED);
	}

	@ParameterizedTest
	@ValueSource(longs = { 0, -1 })
	void aPushMustAddEnergy(long wh) {
		assertThatThrownBy(() -> gateway.pushCredit(device, Energy.ofWh(wh), UUID.randomUUID()))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(gateway.state(meter)).isEmpty();
	}

	@Test
	void aRealMeterIsRefusedNotSilentlySimulated() {
		MeterDevice tuya = new MeterDevice(meter, "TUYA", "dev-1");

		assertThatThrownBy(() -> gateway.pushCredit(tuya, Energy.ofWh(1), UUID.randomUUID()))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("TUYA");
		assertThatThrownBy(() -> gateway.setRelay(tuya, RelayState.OPEN)).isInstanceOf(IllegalArgumentException.class);
		assertThat(gateway.state(meter)).isEmpty();
	}

	@Test
	void aPushThatWouldOverflowLeavesTheReferenceUnapplied() {
		UUID purchase = UUID.randomUUID();
		gateway.pushCredit(device, Energy.ofWh(Long.MAX_VALUE), UUID.randomUUID());

		assertThatThrownBy(() -> gateway.pushCredit(device, Energy.ofWh(1), purchase))
			.isInstanceOf(ArithmeticException.class);
		assertThat(gateway.state(meter).map(DeviceState::creditWh)).contains(Long.MAX_VALUE);
	}

	@Test
	void concurrentRetriesAndPushesNeitherLoseNorDoubleCredit() throws Exception {
		UUID retried = UUID.randomUUID();
		int threads = 16;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<?>> done = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
			for (int i = 0; i < threads; i++) {
				// Half retry one purchase, half push purchases of their own.
				UUID reference = i % 2 == 0 ? retried : UUID.randomUUID();
				done.add(pool.submit(() -> {
					start.await();
					gateway.pushCredit(device, Energy.ofWh(10), reference);
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : done) {
				future.get();
			}
		}

		assertThat(gateway.state(meter).map(DeviceState::creditWh)).contains(10L * (1 + threads / 2));
	}

	@ParameterizedTest
	@ValueSource(strings = { "local", "test" })
	void theSimulatorRunsOnLocalAndTest(String profile) {
		assertThat(gatewaysWithProfile(profile)).hasSize(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "prod", "default" })
	void theSimulatorDoesNotRunElsewhere(String profile) {
		assertThat(gatewaysWithProfile(profile)).isEmpty();
	}

	private static Map<String, MeterGateway> gatewaysWithProfile(String profile) {
		try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
			context.getEnvironment().setActiveProfiles(profile);
			context.register(SimulatedMeterGateway.class);
			context.refresh();
			return context.getBeansOfType(MeterGateway.class);
		}
	}

}
