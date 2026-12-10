package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.gateway.service.RelayState;
import com.theodomart.energy.gateway.serviceImpl.SimulatedMeterGateway.DeviceState;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Replacing a meter carries its credit, and the tenant's refund, over to the new one (DESIGN 17.1, M7-07). */
class MeterReplacementIT extends DeviceCommandIntegrationTest {

	private static final Duration PATIENCE = Duration.ofSeconds(30);

	private static final long BASELINE_WH = 10_000;

	/** ₦2,000 at the scenario's price (DESIGN 6.4). */
	private static final long BOUGHT_WH = 8_103;

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private final ReadingIngestionService readings;

	private PurchaseScenario s;

	private UUID old;

	@Autowired
	MeterReplacementIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger, ReadingIngestionService readings) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.readings = readings;
	}

	/** An active meter that reported a moment ago, with 8,103 Wh bought and 1,000 Wh used. */
	@BeforeEach
	void aTenantWithCreditLeft() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(500_000);
		old = UUID.fromString(s.meter);
		s.buy(s.tenant, s.meter, "buy-1", 200_000).andExpect(status().isCreated());
		readings.ingest(reading(old, BASELINE_WH, now().minusSeconds(120), true));
		readings.ingest(reading(old, BASELINE_WH + 1_000, now().minusSeconds(60), true));
		assertThat(creditWh(old)).isEqualTo(BOUGHT_WH - 1_000);
	}

	@Test
	void creditMovesToANewMeterOnTheSameUnit() throws Exception {
		long left = BOUGHT_WH - 1_000;
		String serial = serial();

		ResultActions replaced = replace(s.landlord, old, serial).andExpect(status().isCreated())
			.andExpect(jsonPath("$.replacedMeterId").value(old.toString()))
			.andExpect(jsonPath("$.meter.serialNumber").value(serial))
			.andExpect(jsonPath("$.meter.status").value("PROVISIONED"))
			.andExpect(jsonPath("$.meter.unitId").value(s.unit))
			.andExpect(jsonPath("$.meter.creditBalanceWh").value(left))
			.andExpect(jsonPath("$.creditMovedWh").value(left))
			.andExpect(jsonPath("$.unbilledGap").value(false));
		UUID replacement = newMeterOf(replaced);
		replaced.andExpect(header().string("Location", "/api/v1/meters/" + replacement));

		assertThat(jdbc.queryForMap("""
				SELECT status, unit_id::text AS unit_id, credit_balance_wh, decommissioned_at IS NOT NULL AS gone
				FROM meters WHERE id = ?
				""", old)).containsEntry("status", "DECOMMISSIONED")
			.containsEntry("unit_id", s.unit)
			.containsEntry("credit_balance_wh", 0L)
			.containsEntry("gone", true);
		assertThat(jdbc.queryForList("""
				SELECT delta_wh FROM meter_credit_entries
				WHERE type = 'ADJUSTMENT' AND meter_id IN (?, ?) ORDER BY delta_wh
				""", Long.class, old, replacement)).containsExactly(-left, left);
		assertThat(jdbc.queryForObject("""
				SELECT payload ->> 'replacementMeterId' FROM audit_log WHERE target_id = ? AND action = 'METER_REPLACED'
				""", String.class, old)).isEqualTo(replacement.toString());
		// The tenant sees the new meter, and only that one.
		mvc.perform(authorised(get("/api/v1/me/tenancies"), s.tenant))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.tenancies.length()").value(1))
			.andExpect(jsonPath("$.tenancies[0].meter.id").value(replacement.toString()));
		// The new device gets the credit through the outbox, and its relay is closed.
		await().atMost(PATIENCE)
			.untilAsserted(
					() -> assertThat(gateway.state(replacement)).contains(new DeviceState(left, RelayState.CLOSED)));
	}

	@Test
	void theNewMeterStartsFromItsOwnRegisterAndBillsTheCarriedCredit() throws Exception {
		UUID replacement = newMeterOf(replace(s.landlord, old, serial()).andExpect(status().isCreated()));

		// A used device's counter starts anywhere: the first reading is only its baseline.
		readings.ingest(reading(replacement, 900_000, now().minusSeconds(30), true));
		readings.ingest(reading(replacement, 900_250, now().minusSeconds(20), true));
		// The old device is still plugged in somewhere. Nobody pays for that.
		readings.ingest(reading(old, BASELINE_WH + 5_000, now().minusSeconds(10), true));

		assertThat(creditWh(replacement)).isEqualTo(BOUGHT_WH - 1_250);
		assertThat(creditWh(old)).isZero();
		assertThat(statusOf(replacement)).isEqualTo("ACTIVE");
		s.buy(s.tenant, old.toString(), "late", 100_000)
			.andExpect(status().is(422))
			.andExpect(jsonPath("$.code").value("METER_NOT_OPERATIONAL"));
	}

	@Test
	void theRefundAtTenancyEndReachesPurchasesMadeOnTheReplacedMeter() throws Exception {
		UUID replacement = newMeterOf(replace(s.landlord, old, serial()).andExpect(status().isCreated()));
		readings.ingest(reading(replacement, 0, now().minusSeconds(30), true));
		s.buy(s.tenant, replacement.toString(), "buy-2", 100_000).andExpect(status().isCreated());
		long left = creditWh(replacement);
		long walletBefore = wallet();

		endTenancy();
		await().atMost(PATIENCE).until(() -> pendingSettlements(replacement) == 1);
		readings.ingest(reading(replacement, 0, now(), false));

		Map<String, Object> settlement = jdbc.queryForMap("SELECT * FROM meter_settlements WHERE meter_id = ?",
				replacement);
		assertThat(settlement).containsEntry("status", "SETTLED").containsEntry("refunded_wh", left);
		assertThat(wallet() - walletBefore).isEqualTo(expectedRefund(left)).isGreaterThan(100_000);
		assertThat(creditWh(replacement)).isZero();
	}

	@Test
	void aMeterStillBeingSettledCannotBeReplaced() throws Exception {
		endTenancy();
		await().atMost(PATIENCE).until(() -> pendingSettlements(old) == 1);

		replace(s.landlord, old, serial()).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));

		assertThat(statusOf(old)).as("rolled back").isNotEqualTo("DECOMMISSIONED");
		assertThat(creditWh(old)).isEqualTo(BOUGHT_WH - 1_000);

		readings.ingest(reading(old, BASELINE_WH + 1_000, now(), false));
		replace(s.landlord, old, serial()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.creditMovedWh").value(0));
	}

	@Test
	void aDeadMetersGapRaisesAnAlert() throws Exception {
		jdbc.update("UPDATE meters SET last_reading_at = now() - interval '3 days' WHERE id = ?", old);

		UUID replacement = newMeterOf(replace(s.landlord, old, serial()).andExpect(status().isCreated())
			.andExpect(jsonPath("$.unbilledGap").value(true)));

		await().atMost(PATIENCE).untilAsserted(() -> assertThat(jdbc.queryForList("""
				SELECT severity || ' ' || (details ->> 'replacementMeterId') FROM alerts
				WHERE meter_id = ? AND type = 'METER_REPLACED_UNBILLED_GAP' AND details ->> 'unbilledSince' IS NOT NULL
				""", String.class, old)).containsExactly("WARNING " + replacement));
	}

	@Test
	void aReplacedDeviceCanBeRegisteredAgainButOneInUseCannot() throws Exception {
		String oldSerial = serialOf(old);
		String inUse = serialOf(UUID.fromString(s.installedMeter(s.newUnit("Flat 2"))));

		replace(s.landlord, old, inUse).andExpect(status().isConflict());
		assertThat(statusOf(old)).as("rolled back").isNotEqualTo("DECOMMISSIONED");
		assertThat(creditWh(old)).isEqualTo(BOUGHT_WH - 1_000);

		replace(s.landlord, old, serial()).andExpect(status().isCreated());
		String again = "{\"serialNumber\": \"%s\", \"gatewayType\": \"SIMULATED\"}".formatted(oldSerial);
		register(again).andExpect(status().isCreated());
		register(again).andExpect(status().isConflict());
	}

	@Test
	void oneDeviceIdIsOneMeterInUse() throws Exception {
		String device = "dev-" + UUID.randomUUID();
		String body = "{\"serialNumber\": \"%s\", \"gatewayType\": \"TUYA\", \"externalDeviceId\": \"%s\"}";

		register(body.formatted(serial(), device)).andExpect(status().isCreated());
		register(body.formatted(serial(), device)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.detail").value("A meter with this device id is already registered."));
	}

	@Test
	void onlyTheOwnerMayReplaceAndOnlyOnce() throws Exception {
		String stranger = new PurchaseScenario(mvc, ledger).landlord;

		replace(stranger, old, serial()).andExpect(status().isNotFound());
		replace(s.tenant, old, serial()).andExpect(status().isForbidden());
		replace(s.landlord, old, "no").andExpect(status().isBadRequest());
		replace(s.landlord, old, serial()).andExpect(status().isCreated());
		replace(s.landlord, old, serial()).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("ILLEGAL_STATE_TRANSITION"));
	}

	@Test
	void aSuspendedMeterMustBeResumedFirst() throws Exception {
		mvc.perform(authorised(post("/api/v1/meters/" + old + "/suspend"), s.landlord)).andExpect(status().isOk());

		replace(s.landlord, old, serial()).andExpect(status().isConflict())
			.andExpect(jsonPath("$.detail").value("Resume this meter before replacing it."));
	}

	/** The meter's row lock decides: the purchase commits first and is carried over, or finds the meter gone. */
	@Test
	void aPurchaseRacingTheReplacementIsCarriedOverOrRefusedNeverLost() throws Exception {
		long before = creditWh(old);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Callable<Integer> purchase = () -> s.buy(s.tenant, old.toString(), "race", 100_000)
				.andReturn()
				.getResponse()
				.getStatus();
			Callable<Integer> replacement = () -> replace(s.landlord, old, serial()).andReturn()
				.getResponse()
				.getStatus();
			List<Future<Integer>> results = pool.invokeAll(List.of(purchase, replacement));

			assertThat(results.get(1).get()).isEqualTo(201);
			assertThat(results.get(0).get()).isIn(201, 422);
			Long bought = jdbc.queryForObject("""
					SELECT coalesce(sum(energy_wh), 0)::bigint FROM energy_purchases
					WHERE meter_id = ? AND amount_kobo = 100000
					""", Long.class, old);
			assertThat(bought > 0).isEqualTo(results.get(0).get() == 201);
			UUID inUse = jdbc.queryForObject(
					"SELECT id FROM meters WHERE unit_id = ?::uuid AND status <> 'DECOMMISSIONED'", UUID.class, s.unit);
			assertThat(creditWh(inUse)).isEqualTo(before + bought);
			assertThat(creditWh(old)).isZero();
		}
		finally {
			pool.shutdown();
		}
	}

	/** From the tenant's purchases on every meter, independently of the service: newest first, shares rounded down. */
	private long expectedRefund(long creditWh) {
		long left = creditWh;
		long refund = 0;
		for (Map<String, Object> row : jdbc.queryForList("""
				SELECT net_kobo, vat_kobo, fee_kobo, energy_wh FROM energy_purchases
				WHERE tenant_id = ? ORDER BY created_at DESC, id DESC
				""", s.tenantId)) {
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

	private void endTenancy() throws Exception {
		mvc.perform(authorised(post("/api/v1/units/" + s.unit + "/tenancy/end"), s.landlord))
			.andExpect(status().isOk());
	}

	private ResultActions replace(String token, UUID meter, String serial) throws Exception {
		return mvc.perform(authorised(post("/api/v1/meters/" + meter + "/replace"), token)
			.content("{\"serialNumber\": \"%s\", \"gatewayType\": \"SIMULATED\"}".formatted(serial)));
	}

	private ResultActions register(String body) throws Exception {
		return mvc.perform(authorised(post("/api/v1/meters"), s.landlord).content(body));
	}

	private static UUID newMeterOf(ResultActions replaced) throws Exception {
		return UUID.fromString(JsonPath.read(replaced.andReturn().getResponse().getContentAsString(), "$.meter.id"));
	}

	private static String serial() {
		return "NEW-" + UUID.randomUUID().toString().substring(0, 18).toUpperCase();
	}

	private static Instant now() {
		return Instant.now().truncatedTo(ChronoUnit.MILLIS);
	}

	private static MeterReading reading(UUID meter, long registerWh, Instant readAt, boolean relayClosed) {
		return new MeterReading(meter, registerWh, 2_300, relayClosed ? 400 : 0, relayClosed, readAt);
	}

	private long pendingSettlements(UUID meter) {
		return jdbc.queryForObject("SELECT count(*) FROM meter_settlements WHERE meter_id = ? AND status = 'PENDING'",
				Long.class, meter);
	}

	private long wallet() {
		return ledger.wallet(s.tenantId).balanceKobo();
	}

	private long creditWh(UUID meter) {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter);
	}

	private String statusOf(UUID meter) {
		return jdbc.queryForObject("SELECT status FROM meters WHERE id = ?", String.class, meter);
	}

	private String serialOf(UUID meter) {
		return jdbc.queryForObject("SELECT serial_number FROM meters WHERE id = ?", String.class, meter);
	}

}
