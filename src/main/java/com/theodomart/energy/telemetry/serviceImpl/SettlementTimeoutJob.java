package com.theodomart.energy.telemetry.serviceImpl;

import com.theodomart.energy.telemetry.service.SettlementService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** DESIGN 17.10: a meter with no final reading within the timeout is settled on its last known reading. */
@Component
public class SettlementTimeoutJob {

	private final SettlementService settlements;

	public SettlementTimeoutJob(SettlementService settlements) {
		this.settlements = settlements;
	}

	@Scheduled(initialDelayString = "${meterpay.telemetry.settlement.check-interval}",
			fixedDelayString = "${meterpay.telemetry.settlement.check-interval}")
	public int settleOverdue() {
		return settlements.settleOverdue();
	}

}
