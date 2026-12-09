package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import com.theodomart.energy.telemetry.service.SettlementService;
import com.theodomart.energy.telemetry.serviceImpl.SettlementTimeoutJob;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Ending a tenancy settles its meter (DESIGN 17.10, M6-08): the relay opens through the outbox and the settlement
 * consumer, and the unused credit is refunded once the final reading is in, or after the timeout.
 */
class TenancySettlementIT extends DeviceCommandIntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private static final long BASELINE_WH = 10_000;

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private final ReadingIngestionService readings;

	private final SettlementService settlements;

	private final SettlementTimeoutJob timeoutJob;

	private PurchaseScenario s;

	private UUID meter;

	private Instant start;

	@Autowired
	TenancySettlementIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger, ReadingIngestionService readings,
			SettlementService settlements, SettlementTimeoutJob timeoutJob) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.readings = readings;
		this.settlements = settlements;
		this.timeoutJob = timeoutJob;
	}

	/** Two purchases on an active meter, then 1,000 Wh used, so some of the older purchase is used up too. */
	@BeforeEach
	void aTenantWhoBoughtTwiceAndUsedSome() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(500_000);
		meter = UUID.fromString(s.meter);
		jdbc.update("UPDATE meters SET status = 'ACTIVE', low_credit_threshold_wh = 0 WHERE id = ?", meter);
		awaitPushed(buy("buy-1", 200_000));
		awaitPushed(buy("buy-2", 100_000));
		start = Instant.now().minus(10, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
		readings.ingest(reading(BASELINE_WH, start, true));
		readings.ingest(reading(BASELINE_WH + 1_000, start.plusSeconds(60), true));
	}

	@Test
	void relayOpensBeforeSettlement() throws Exception {
		long creditBefore = creditWh();
		long walletBefore = wallet();

		UUID tenancy = endTenancy();

		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.OPEN));
		assertThat(settlement(tenancy).get("status")).isEqualTo("PENDING");
		assertThat(creditWh()).as("nothing refunded before the final reading").isEqualTo(creditBefore);
		assertThat(wallet()).isEqualTo(walletBefore);
		assertThat(refundEntries(tenancy)).isZero();
	}

	@Test
	void unusedCreditRefundedNewestPurchaseFirst() throws Exception {
		long walletBefore = wallet();
		UUID tenancy = endTenancy();
		awaitRelayOpen();

		// The final reading: relay open, 30 Wh more used before it opened. That is billed first.
		readings.ingest(reading(BASELINE_WH + 1_030, Instant.now().truncatedTo(ChronoUnit.MILLIS), false));

		long left = purchasedWh() - 1_030;
		assertThat(settlement(tenancy)).containsEntry("status", "SETTLED")
			.containsEntry("settled_from", "READING")
			.containsEntry("refunded_wh", left);
		assertThat(wallet() - walletBefore).isEqualTo(expectedRefund(left));
		assertThat(refundEntries(tenancy)).isEqualTo(1);
		assertThat(creditWh()).isZero();
		assertThat(meterStatus()).isEqualTo("CUTOFF");
		assertThat(auditActions(tenancy)).as("the tenant joined, the landlord ended it, the final reading settled it")
			.containsExactly("TENANCY_STARTED " + s.tenantId, "TENANCY_ENDED " + landlordId(),
					"TENANCY_SETTLED system");
	}

	@Test
	void duplicateEndEventRefundsOnce() throws Exception {
		UUID tenancy = endTenancy();
		awaitRelayOpen();
		readings.ingest(reading(BASELINE_WH + 1_030, Instant.now().truncatedTo(ChronoUnit.MILLIS), false));
		long walletAfter = wallet();
		Map<String, Object> settled = settlement(tenancy);

		// The event again, as an at-least-once redelivery would bring it, then a later reading and the timeout job.
		Instant endedAt = ((Timestamp) settled.get("ended_at")).toInstant();
		settlements.begin(tenancy, UUID.fromString(s.unit), s.tenantId, landlordId(), endedAt);
		readings.ingest(reading(BASELINE_WH + 1_030, Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.MILLIS), false));
		jdbc.update("UPDATE meter_settlements SET ended_at = ended_at - interval '7 hours' WHERE tenancy_id = ?",
				tenancy);
		timeoutJob.settleOverdue();

		assertThat(refundEntries(tenancy)).isEqualTo(1);
		assertThat(wallet()).isEqualTo(walletAfter);
		assertThat(auditActions(tenancy)).as("settled once, audited once")
			.containsExactly("TENANCY_STARTED " + s.tenantId, "TENANCY_ENDED " + landlordId(),
					"TENANCY_SETTLED system");
		assertThat(settlement(tenancy)).containsEntry("settled_from", "READING")
			.containsEntry("refund_kobo", settled.get("refund_kobo"));
		assertThat(creditWh()).isZero();
	}

	@Test
	void settlesFromLastReadingAfterTimeout() throws Exception {
		long walletBefore = wallet();
		long left = creditWh();
		UUID tenancy = endTenancy();
		awaitRelayOpen();

		// No final reading comes. Six hours later the job settles on the last one known.
		jdbc.update("UPDATE meter_settlements SET ended_at = ended_at - interval '7 hours' WHERE tenancy_id = ?",
				tenancy);
		assertThat(timeoutJob.settleOverdue()).isPositive();

		assertThat(settlement(tenancy)).containsEntry("status", "SETTLED")
			.containsEntry("settled_from", "TIMEOUT")
			.containsEntry("refunded_wh", left);
		assertThat(wallet() - walletBefore).isEqualTo(expectedRefund(left));
		assertThat(creditWh()).isZero();
		assertThat(meterStatus()).isEqualTo("CUTOFF");
		// Someone should check a meter that never sent its final reading (M7-01).
		await().atMost(PATIENCE).untilAsserted(() -> assertThat(jdbc.queryForList(
				"SELECT type FROM alerts WHERE meter_id = ? AND details ->> 'tenancyId' = ?", String.class, meter,
				tenancy.toString()))
			.containsExactly("SETTLED_WITHOUT_FINAL_READING"));
	}

	/**
	 * Worked out here from the purchase rows, independently of the service: newest first, each purchase's net, VAT
	 * and fee in proportion to the energy left of it, each rounded down.
	 */
	private long expectedRefund(long creditWh) {
		List<Map<String, Object>> rows = jdbc.queryForList("""
				SELECT net_kobo, vat_kobo, fee_kobo, energy_wh FROM energy_purchases
				WHERE meter_id = ? ORDER BY created_at DESC, id DESC
				""", meter);
		long left = creditWh;
		long refund = 0;
		for (Map<String, Object> row : rows) {
			long energy = (Long) row.get("energy_wh");
			long take = Math.min(left, energy);
			for (String part : List.of("net_kobo", "vat_kobo", "fee_kobo")) {
				refund += (Long) row.get(part) * take / energy;
			}
			left -= take;
		}
		assertThat(left).isZero();
		return refund;
	}

	private List<String> auditActions(UUID tenancy) {
		return jdbc.queryForList(
				"SELECT action || ' ' || coalesce(actor_id::text, 'system') FROM audit_log WHERE target_id = ? ORDER BY seq",
				String.class, tenancy);
	}

	private UUID endTenancy() throws Exception {
		mvc.perform(authorised(post("/api/v1/units/" + s.unit + "/tenancy/end"), s.landlord))
			.andExpect(status().isOk());
		UUID tenancy = jdbc.queryForObject("SELECT id FROM tenancies WHERE unit_id = ?::uuid AND status = 'ENDED'",
				UUID.class, s.unit);
		assertThat(jdbc.queryForObject(
				"SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND event_type = 'TenancyEnded'", Long.class,
				tenancy))
			.isEqualTo(1);
		return tenancy;
	}

	private void awaitRelayOpen() {
		await().atMost(PATIENCE)
			.untilAsserted(() -> assertThat(gateway.state(meter).map(DeviceState::relay)).contains(RelayState.OPEN));
	}

	private Map<String, Object> settlement(UUID tenancy) {
		await().atMost(PATIENCE)
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM meter_settlements WHERE tenancy_id = ?", Long.class,
					tenancy) == 1);
		return jdbc.queryForMap("SELECT * FROM meter_settlements WHERE tenancy_id = ?", tenancy);
	}

	private long refundEntries(UUID tenancy) {
		return jdbc.queryForObject("SELECT count(*) FROM journal_entries WHERE entry_type = 'REFUND' AND reference_id = ?",
				Long.class, tenancy);
	}

	private UUID landlordId() {
		return jdbc.queryForObject("SELECT landlord_id FROM meters WHERE id = ?", UUID.class, meter);
	}

	private long purchasedWh() {
		return jdbc.queryForObject("SELECT sum(energy_wh) FROM energy_purchases WHERE meter_id = ?", Long.class, meter);
	}

	private long wallet() {
		return ledger.wallet(s.tenantId).balanceKobo();
	}

	private long creditWh() {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter);
	}

	private String meterStatus() {
		return jdbc.queryForObject("SELECT status FROM meters WHERE id = ?", String.class, meter);
	}

	private MeterReading reading(long registerWh, Instant readAt, boolean relayClosed) {
		return new MeterReading(meter, registerWh, 2_300, relayClosed ? 400 : 0, relayClosed, readAt);
	}

	private UUID buy(String key, long kobo) throws Exception {
		String body = s.buy(s.tenant, s.meter, key, kobo)
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return UUID.fromString(JsonPath.read(body, "$.id"));
	}

	private void awaitPushed(UUID purchase) {
		await().atMost(PATIENCE)
			.until(() -> "CREDIT_PUSHED".equals(jdbc.queryForObject(
					"SELECT status FROM energy_purchases WHERE id = ?", String.class, purchase)));
	}

}
