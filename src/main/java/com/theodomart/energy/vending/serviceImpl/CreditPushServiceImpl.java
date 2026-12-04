package com.theodomart.energy.vending.serviceImpl;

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
import com.theodomart.energy.vending.service.CreditPushService;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Not @Transactional as a whole: the device is called between two short transactions, as Paystack is (DESIGN 8.1). */
@Service
public class CreditPushServiceImpl implements CreditPushService {

	private static final Logger log = LoggerFactory.getLogger(CreditPushServiceImpl.class);

	private final EnergyPurchaseRepository purchases;

	private final MeterService meters;

	private final MeterGateway gateway;

	private final TransactionTemplate transactions;

	private final Clock clock;

	public CreditPushServiceImpl(EnergyPurchaseRepository purchases, MeterService meters, MeterGateway gateway,
			PlatformTransactionManager transactionManager, Clock clock) {
		this.purchases = purchases;
		this.meters = meters;
		this.gateway = gateway;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	@Override
	public void push(UUID purchaseId, boolean meterWasCutOff) {
		EnergyPurchase purchase = transactions.execute(status -> purchases.findById(purchaseId))
			.orElseThrow(() -> new ResourceNotFoundException("Purchase " + purchaseId + " was not found."));
		if (purchase.getStatus() == PurchaseStatus.CREDIT_PUSHED) {
			log.info("Credit push skipped, already pushed: purchaseId={}", purchaseId);
			return;
		}
		MeterDeviceView meter = meters.device(purchase.getMeterId());
		if ("DECOMMISSIONED".equals(meter.status())) {
			// The device is gone, so no retry can succeed. The credit stays on the cloud balance, and moving it to a
			// replacement meter is M7-07's job.
			log.warn("Credit push skipped, meter decommissioned: purchaseId={} meterId={}", purchaseId, meter.meterId());
			return;
		}
		MeterDevice device = new MeterDevice(meter.meterId(), meter.gatewayType(), meter.externalDeviceId());

		// Credit first, so the meter already holds it when the power comes back.
		gateway.pushCredit(device, Energy.ofWh(purchase.getEnergyWh()), purchaseId);
		// Close the relay only if this purchase brought the meter back, and it has not been cut off again since: a
		// late push must not restore power that a newer cutoff removed.
		boolean reconnect = meterWasCutOff && !"CUTOFF".equals(meter.status());
		if (reconnect) {
			gateway.setRelay(device, RelayState.CLOSED);
			// A reading may have cut the meter off again, and the supply consumer opened the relay, while this command
			// was on its way. The supply consumer checks the same way after opening, so the relay converges.
			if ("CUTOFF".equals(meters.device(meter.meterId()).status())) {
				gateway.setRelay(device, RelayState.OPEN);
				reconnect = false;
				log.info("Meter cut off again while being restored, relay opened: purchaseId={} meterId={}",
						purchaseId, meter.meterId());
			}
		}

		boolean marked = transactions.execute(status -> {
			EnergyPurchase current = purchases.findById(purchaseId).orElseThrow();
			boolean changed = current.markCreditPushed(clock.instant());
			if (changed) {
				purchases.saveAndFlush(current);
			}
			return changed;
		});
		log.info("Credit pushed to meter: purchaseId={} meterId={} energyWh={} relayClosed={} marked={}", purchaseId,
				meter.meterId(), purchase.getEnergyWh(), reconnect, marked);
	}

}
