package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.telemetry.service.IngestOutcome;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Credit enforcement at zero (DESIGN 7.2, M6-05): the cloud cuts the meter off, the supply consumer opens its relay,
 * and a purchase brings it back through the credit push.
 */
class CutoffIT extends DeviceCommandIntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private final MeterCreditService credits;

	private final ReadingIngestionService readings;

	private final TransactionTemplate transactions;

	private PurchaseScenario s;

	private UUID meter;

	@Autowired
	CutoffIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger, MeterCreditService credits,
			ReadingIngestionService readings, PlatformTransactionManager transactionManager) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.credits = credits;
		this.readings = readings;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	@BeforeEach
	void anActiveMeterWithATenantWhoHasMoney() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(500_000);
		meter = UUID.fromString(s.meter);
		// No threshold, so the restored meter is ACTIVE rather than LOW_CREDIT and the test is about the cutoff only.
		jdbc.update("UPDATE meters SET status = 'ACTIVE', low_credit_threshold_wh = 0 WHERE id = ?", meter);
	}

	@Test
	void meterIsCutOffAtZeroAndRestoredAfterPurchase() throws Exception {
		UUID first = buy("buy-1", 200_000);
		awaitPurchase(first, "CREDIT_PUSHED");
		long credit = creditWh();
		Instant start = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.MILLIS);

		assertThat(readings.ingest(reading(40_000, start))).isEqualTo(IngestOutcome.STORED);
		assertThat(readings.ingest(reading(40_000 + credit - 1, start.plusSeconds(30)))).isEqualTo(IngestOutcome.STORED);
		assertThat(meterStatus()).as("one Wh left").isEqualTo("ACTIVE");
		readings.ingest(reading(40_000 + credit + 50, start.plusSeconds(60)));

		assertThat(meterStatus()).isEqualTo("CUTOFF");
		assertThat(creditWh()).isEqualTo(-50);
		assertThat(cutoffEvents()).isEqualTo(1);
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.OPEN));
		readings.ingest(reading(40_000 + credit + 80, start.plusSeconds(90)));
		assertThat(cutoffEvents()).as("a cut off meter is not cut off again").isEqualTo(1);

		UUID second = buy("buy-2", 200_000);

		assertThat(meterStatus()).isEqualTo("ACTIVE");
		awaitPurchase(second, "CREDIT_PUSHED");
		assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.CLOSED);
	}

	/**
	 * A suspension leaves the power on and readings keep deducting (DESIGN 17.9), so a meter can run out of credit
	 * while suspended. Resuming it to ACTIVE would give free power: it resumes to CUTOFF instead, and is cut off.
	 */
	@Test
	void creditExhaustedWhileSuspendedResumesToCutoff() throws Exception {
		UUID purchase = buy("buy-1", 100_000);
		awaitPurchase(purchase, "CREDIT_PUSHED");
		long credit = creditWh();

		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/suspend"), s.landlord))
			.andExpect(status().isOk());
		transactions.executeWithoutResult(tx -> credits.apply(new CreditChangeCommand(meter,
				CreditEntryType.CONSUMPTION, Energy.ofWh(-(credit + 120)), UUID.randomUUID())));
		assertThat(gateway.state(meter).map(DeviceState::relay)).as("the power stays on while suspended")
			.contains(RelayState.CLOSED);

		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/resume"), s.landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("CUTOFF"))
			.andExpect(jsonPath("$.creditBalanceWh").value(-120));
		assertThat(jdbc.queryForObject("SELECT status_before_suspension FROM meters WHERE id = ?", String.class, meter))
			.isNull();
		assertThat(cutoffEvents()).isEqualTo(1);
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.OPEN));
	}

	private MeterReading reading(long registerWh, Instant readAt) {
		return new MeterReading(meter, registerWh, 2_300, 400, true, readAt);
	}

	private UUID buy(String key, long kobo) throws Exception {
		String body = s.buy(s.tenant, s.meter, key, kobo)
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return UUID.fromString(JsonPath.read(body, "$.id"));
	}

	private void awaitPurchase(UUID purchase, String expected) {
		await().atMost(PATIENCE)
			.until(() -> expected.equals(jdbc.queryForObject("SELECT status FROM energy_purchases WHERE id = ?",
					String.class, purchase)));
	}

	private String meterStatus() {
		return jdbc.queryForObject("SELECT status FROM meters WHERE id = ?", String.class, meter);
	}

	private long creditWh() {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter);
	}

	private long cutoffEvents() {
		return jdbc.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'MeterCutoff'", Long.class,
				meter);
	}

}
