package com.theodomart.energy.vending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.common.web.CorrelationIdFilter;
import com.theodomart.energy.gateway.service.MeterDevice;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import com.theodomart.energy.ledger.service.LedgerService;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A purchase reaches the meter's device through the outbox, Kafka and the credit push consumer (DESIGN 8.2 step 5).
 * The only test context that runs the consumer, so no other cached context takes its partitions.
 */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "meterpay.vending.credit-push.auto-startup=true")
class CreditPushIT extends IntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	@MockitoSpyBean
	private SimulatedMeterGateway gateway;

	private PurchaseScenario s;

	private UUID meter;

	@Autowired
	CreditPushIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
	}

	@BeforeEach
	void aTenantWithMoneyAndAPricedMeter() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(500_000);
		meter = UUID.fromString(s.meter);
	}

	@Test
	void aPurchaseOnACutOffMeterReachesTheDeviceAndRestoresPower(CapturedOutput output) throws Exception {
		jdbc.update("UPDATE meters SET status = 'CUTOFF' WHERE id = ?", meter);
		gateway.setRelay(new MeterDevice(meter, "SIMULATED", null), RelayState.OPEN);
		String correlationId = UUID.randomUUID().toString();

		UUID purchase = buy("buy-1", 200_000, correlationId);

		awaitStatus(purchase, "CREDIT_PUSHED");
		assertThat(gateway.state(meter)).contains(new DeviceState(8_103, RelayState.CLOSED));
		// The request's correlation ID crossed the outbox and Kafka into the consumer's logs (DESIGN 8.4).
		assertThat(output.getAll()).containsPattern(
				"\\[" + correlationId + "\\].*Credit pushed to meter: purchaseId=" + purchase);
	}

	@Test
	void aPurchaseOnAnActiveMeterLeavesTheRelayAlone() throws Exception {
		UUID purchase = buy("buy-1", 200_000, UUID.randomUUID().toString());

		awaitStatus(purchase, "CREDIT_PUSHED");
		assertThat(gateway.state(meter)).contains(new DeviceState(8_103, RelayState.CLOSED));
		verify(gateway, times(0)).setRelay(argThat(device -> device.meterId().equals(meter)), any());
	}

	@Test
	void aDeviceThatFailsIsRetriedUntilTheCreditLands() throws Exception {
		doThrow(new IllegalStateException("device busy")).doCallRealMethod()
			.when(gateway)
			.pushCredit(argThat(device -> device.meterId().equals(meter)), any(), any());

		UUID purchase = buy("buy-1", 200_000, UUID.randomUUID().toString());

		awaitStatus(purchase, "CREDIT_PUSHED");
		verify(gateway, times(2)).pushCredit(argThat(device -> device.meterId().equals(meter)), any(), eq(purchase));
		assertThat(gateway.state(meter).map(DeviceState::creditWh)).contains(8_103L);
	}

	@Test
	void aMeterTheGatewayCannotDriveIsGivenUpOnAtOnce(CapturedOutput output) throws Exception {
		jdbc.update("UPDATE meters SET gateway_type = 'TUYA', external_device_id = 'dev-1' WHERE id = ?", meter);

		UUID purchase = buy("buy-1", 200_000, UUID.randomUUID().toString());

		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(output.getAll())
				.contains("Credit push gave up, purchase left pending: purchaseId=" + purchase));
		verify(gateway, times(1)).pushCredit(argThat(device -> device.meterId().equals(meter)), any(), any());
		assertThat(purchaseStatus(purchase)).isEqualTo("CREDIT_PUSH_PENDING");
	}

	private UUID buy(String key, long kobo, String correlationId) throws Exception {
		String body = mvc
			.perform(PurchaseScenario.authorised(post("/api/v1/meters/" + s.meter + "/purchases"), s.tenant)
				.header("Idempotency-Key", key)
				.header(CorrelationIdFilter.HEADER, correlationId)
				.content("{\"amountKobo\": " + kobo + "}"))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return UUID.fromString(JsonPath.read(body, "$.id"));
	}

	private void awaitStatus(UUID purchase, String expected) {
		await().atMost(PATIENCE).until(() -> expected.equals(purchaseStatus(purchase)));
	}

	private String purchaseStatus(UUID purchase) {
		return jdbc.queryForObject("SELECT status FROM energy_purchases WHERE id = ?", String.class, purchase);
	}

}
