package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.MeterGateway;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.meter.service.MeterDeviceView;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.telemetry.service.SupplyService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Not @Transactional: no transaction is held open across the call to the device (DESIGN 8.1). */
@Service
public class SupplyServiceImpl implements SupplyService {

	private static final Logger log = LoggerFactory.getLogger(SupplyServiceImpl.class);

	private static final String DECOMMISSIONED = "DECOMMISSIONED";

	private final MeterService meters;

	private final MeterGateway gateway;

	public SupplyServiceImpl(MeterService meters, MeterGateway gateway) {
		this.meters = meters;
		this.gateway = gateway;
	}

	@Override
	public void cutOff(UUID meterId) {
		MeterDeviceView meter = meters.device(meterId);
		if (meter.supplyAllowed() || DECOMMISSIONED.equals(meter.status())) {
			// A purchase restored it before this event arrived, and its credit push closes the relay.
			log.info("Cutoff skipped, meter has supply again or is gone: meterId={} status={}", meterId,
					meter.status());
			return;
		}
		MeterDevice device = new MeterDevice(meter.meterId(), meter.gatewayType(), meter.externalDeviceId());
		gateway.setRelay(device, RelayState.OPEN);

		// A purchase may have restored the meter, and its push closed the relay, while this command was on its way.
		// The credit push checks the same way after closing, so the relay converges on the state the cloud has.
		MeterDeviceView now = meters.device(meterId);
		if (now.supplyAllowed()) {
			gateway.setRelay(device, RelayState.CLOSED);
			log.info("Meter restored while being cut off, relay closed again: meterId={} status={}", meterId,
					now.status());
			return;
		}
		log.info("Meter supply cut off, relay open: meterId={}", meterId);
	}

	@Override
	public void startReplacement(UUID replacementId, UUID replacedId, long creditWh) {
		MeterDeviceView meter = meters.device(replacementId);
		if (creditWh <= 0 || DECOMMISSIONED.equals(meter.status())) {
			log.info("No credit to load on the replacement: meterId={} status={} creditWh={}", replacementId,
					meter.status(), creditWh);
			return;
		}
		MeterDevice device = new MeterDevice(meter.meterId(), meter.gatewayType(), meter.externalDeviceId());
		gateway.pushCredit(device, Energy.ofWh(creditWh), replacedId);
		if (meter.supplyAllowed()) {
			gateway.setRelay(device, RelayState.CLOSED);
			// Cut off while this was on its way: the cutoff's own command may have gone first, so repeat it.
			if (!meters.device(replacementId).supplyAllowed()) {
				gateway.setRelay(device, RelayState.OPEN);
			}
		}
		log.info("Credit loaded on the replacement: meterId={} replacedMeterId={} creditWh={}", replacementId,
				replacedId, creditWh);
	}

}
