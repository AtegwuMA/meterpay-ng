package com.theodomart.energy.gateway.serviceImpl;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.RelayState;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Stands in for real meters, so the whole platform runs with no hardware (DESIGN 2, ADR-0009). Each device is held in
 * memory and behaves like a prepaid meter's own firmware: it keeps a credit register and a relay, and applies a credit
 * push once however often it is retried. State is lost on restart and is not shared between instances: it is a
 * simulator, and the cloud balance on {@code meters} stays the record.
 *
 * <p>Off unless {@code meterpay.gateway.simulator.enabled} is true (DESIGN 17.8): on in {@code local} and
 * {@code test}, and on the demo server, which has no real meters. A deployment with neither this nor a real gateway
 * fails at startup, rather than silently simulating meters people pay for.
 */
@Service
@ConditionalOnProperty(prefix = "meterpay.gateway.simulator", name = "enabled", havingValue = "true")
public class SimulatedMeterGateway implements MeterGateway {

	static final String GATEWAY_TYPE = "SIMULATED";

	private static final Logger log = LoggerFactory.getLogger(SimulatedMeterGateway.class);

	private final Map<UUID, SimulatedDevice> devices = new ConcurrentHashMap<>();

	@Override
	public void pushCredit(MeterDevice device, Energy energy, UUID referenceId) {
		requireSimulated(device);
		Objects.requireNonNull(energy, "energy");
		Objects.requireNonNull(referenceId, "referenceId");
		if (!energy.isPositive()) {
			throw new IllegalArgumentException("A credit push must add energy, not " + energy.wh() + " Wh");
		}
		boolean applied = deviceFor(device.meterId()).credit(energy.wh(), referenceId);
		log.info("Simulated meter credit {}: meterId={} energyWh={} referenceId={}",
				applied ? "pushed" : "already applied", device.meterId(), energy.wh(), referenceId);
	}

	@Override
	public void setRelay(MeterDevice device, RelayState state) {
		requireSimulated(device);
		Objects.requireNonNull(state, "state");
		deviceFor(device.meterId()).relay(state);
		log.info("Simulated meter relay set: meterId={} relay={}", device.meterId(), state);
	}

	/**
	 * What the device itself holds, for tests and for the reading simulator (M6-02), which must respect the relay.
	 * Empty for a meter that has never been sent a command: it would report an empty register and a closed relay.
	 */
	public Optional<DeviceState> state(UUID meterId) {
		return Optional.ofNullable(devices.get(meterId)).map(SimulatedDevice::snapshot);
	}

	private SimulatedDevice deviceFor(UUID meterId) {
		return devices.computeIfAbsent(meterId, id -> new SimulatedDevice());
	}

	private static void requireSimulated(MeterDevice device) {
		Objects.requireNonNull(device, "device");
		if (!GATEWAY_TYPE.equals(device.gatewayType())) {
			throw new IllegalArgumentException(
					"The simulator cannot drive a " + device.gatewayType() + " meter: " + device.meterId());
		}
	}

	/** A copy of the device's state at one moment. */
	public record DeviceState(long creditWh, RelayState relay) {

	}

	/** One device. Synchronized so a credit and its reference are recorded together, as firmware would. */
	private static final class SimulatedDevice {

		private long creditWh;

		private RelayState relay = RelayState.CLOSED;

		private final Set<UUID> appliedReferences = new HashSet<>();

		synchronized boolean credit(long wh, UUID referenceId) {
			if (appliedReferences.contains(referenceId)) {
				return false;
			}
			// Add first: an overflow must leave the reference unapplied, so nothing claims a credit that never landed.
			creditWh = Math.addExact(creditWh, wh);
			appliedReferences.add(referenceId);
			return true;
		}

		synchronized void relay(RelayState state) {
			relay = state;
		}

		synchronized DeviceState snapshot() {
			return new DeviceState(creditWh, relay);
		}

	}

}
