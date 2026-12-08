package com.theodomart.energy.vending;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.alerting.service.NotificationSender;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The one test context that runs the consumers of {@code energy.events.v1}: the credit push (DESIGN 8.2 step 5), the
 * supply after a cutoff (M6-05), the settlement at tenancy end (M6-08) and alerting (M7-01). Every test of them shares
 * it. A second context running the same consumer groups would take some of their partitions, and command its own
 * simulator instead of the one the test looks at.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = { "meterpay.vending.credit-push.auto-startup=true",
		"meterpay.telemetry.supply.auto-startup=true", "meterpay.telemetry.settlement.auto-startup=true",
		"meterpay.alerting.auto-startup=true" })
public abstract class DeviceCommandIntegrationTest extends IntegrationTest {

	@MockitoSpyBean
	protected SimulatedMeterGateway gateway;

	/** The logging sender, watched so tests can see who was told what (M7-03). */
	@MockitoSpyBean
	protected NotificationSender notifications;

}
