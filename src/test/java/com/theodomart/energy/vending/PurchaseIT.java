package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.ledger.service.LedgerService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Buying energy end to end against the real schema (DESIGN 8.2, M5-03). */
@AutoConfigureMockMvc
class PurchaseIT extends IntegrationTest {

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private PurchaseScenario s;

	@Autowired
	PurchaseIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
	}

	@BeforeEach
	void aTenantWithMoneyAndAPricedMeter() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(500_000);
	}

	@Test
	void aPurchaseReturnsTheFullReceiptAndMovesMoneyAndCreditTogether() throws Exception {
		String body = s.buy(s.tenant, s.meter, "buy-1", 200_000)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.meterId").value(s.meter))
			.andExpect(jsonPath("$.status").value("CREDIT_PUSH_PENDING"))
			.andExpect(jsonPath("$.amountKobo").value(200_000))
			.andExpect(jsonPath("$.vatBasisPoints").value(750))
			.andExpect(jsonPath("$.vatKobo").value(13_953))
			.andExpect(jsonPath("$.feeKobo").value(3_720))
			.andExpect(jsonPath("$.netKobo").value(182_327))
			.andExpect(jsonPath("$.energyWh").value(8_103))
			.andExpect(jsonPath("$.tariffVersionId").isNotEmpty())
			.andExpect(jsonPath("$.createdAt").isNotEmpty())
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID purchase = UUID.fromString(JsonPath.read(body, "$.id"));

		assertThat(walletKobo()).isEqualTo(300_000);
		assertThat(meterCreditWh()).isEqualTo(8_103);
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM meter_credit_entries
				WHERE type = 'PURCHASE' AND reference_id = ? AND delta_wh = 8103 AND balance_after_wh = 8103
				""", Integer.class, purchase)).isOne();
		// The receipt row points at the money movement, and the money movement at the receipt.
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM energy_purchases p JOIN journal_entries j ON j.id = p.journal_entry_id
				WHERE p.id = ? AND j.reference_type = 'ENERGY_PURCHASE' AND j.reference_id = p.id
				""", Integer.class, purchase)).isOne();
		Map<String, Object> event = jdbc.queryForMap("""
				SELECT aggregate_type, payload->>'meterId' AS meter, payload->>'energyWh' AS energy,
					payload->>'meterWasCutOff' AS cut_off
				FROM outbox_events WHERE aggregate_id = ? AND event_type = 'EnergyPurchased'
				""", purchase);
		assertThat(event).containsEntry("aggregate_type", "ENERGY_PURCHASE")
			.containsEntry("meter", s.meter)
			.containsEntry("energy", "8103")
			.containsEntry("cut_off", "false");
	}

	@Test
	void theSameKeyTwiceBuysOnceAndReturnsTheSameReceipt() throws Exception {
		String first = s.buy(s.tenant, s.meter, "buy-1", 200_000)
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();

		String again = s.buy(s.tenant, s.meter, "buy-1", 200_000)
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();

		assertThat(JsonPath.<String>read(again, "$.id")).isEqualTo(JsonPath.read(first, "$.id"));
		assertThat(walletKobo()).isEqualTo(300_000);
		assertThat(meterCreditWh()).isEqualTo(8_103);
		assertThat(purchases()).isOne();
	}

	@Test
	void theSameKeyForAnotherAmountIsRefused() throws Exception {
		s.buy(s.tenant, s.meter, "buy-1", 200_000).andExpect(status().isCreated());

		s.buy(s.tenant, s.meter, "buy-1", 100_000)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
		assertThat(walletKobo()).isEqualTo(300_000);
	}

	@Test
	void aShortWalletIsRefusedAndNothingChanges() throws Exception {
		s.buy(s.tenant, s.meter, "buy-1", 600_000)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("INSUFFICIENT_WALLET_BALANCE"));

		assertThat(walletKobo()).isEqualTo(500_000);
		assertThat(meterCreditWh()).isZero();
		assertThat(purchases()).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM meter_credit_entries WHERE meter_id = ?::uuid",
				Integer.class, s.meter)).isZero();
	}

	@Test
	void aSuspendedMeterCannotBeCredited() throws Exception {
		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/suspend"), s.landlord))
			.andExpect(status().isOk());

		s.buy(s.tenant, s.meter, "buy-1", 200_000)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("METER_NOT_OPERATIONAL"));
		assertThat(walletKobo()).isEqualTo(500_000);
	}

	@Test
	void aBuildingWithoutAPriceCannotSell() throws Exception {
		PurchaseScenario unpriced = new PurchaseScenario(mvc, ledger);
		unpriced.fund(500_000);

		unpriced.buy(unpriced.tenant, unpriced.meter, "buy-1", 200_000)
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("METER_NOT_OPERATIONAL"));
	}

	@Test
	void aCutOffMeterIsBackOnAfterAPurchase() throws Exception {
		jdbc.update("UPDATE meters SET status = 'CUTOFF', credit_balance_wh = -40 WHERE id = ?::uuid", s.meter);

		String body = s.buy(s.tenant, s.meter, "buy-1", 10_000)
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();

		assertThat(jdbc.queryForObject("SELECT status FROM meters WHERE id = ?::uuid", String.class, s.meter))
			.as("restored even though the credit is below the threshold").isEqualTo("ACTIVE");
		assertThat(meterCreditWh()).isEqualTo(-40 + JsonPath.<Integer>read(body, "$.energyWh"));
		assertThat(jdbc.queryForObject(
				"SELECT payload->>'meterWasCutOff' FROM outbox_events WHERE aggregate_id = ?::uuid", String.class,
				JsonPath.<String>read(body, "$.id")))
			.isEqualTo("true");
	}

	@Test
	void anotherTenantAndAFormerTenantAreToldTheMeterDoesNotExist() throws Exception {
		String neighbour = s.tenantOf(s.newUnit("Flat 2"));
		s.buy(neighbour, s.meter, "buy-1", 200_000).andExpect(status().isNotFound());

		mvc.perform(authorised(post("/api/v1/units/" + s.unit + "/tenancy/end"), s.landlord))
			.andExpect(status().isOk());
		s.buy(s.tenant, s.meter, "buy-2", 200_000)
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		s.buy(s.tenant, UUID.randomUUID().toString(), "buy-3", 200_000).andExpect(status().isNotFound());
		assertThat(walletKobo()).isEqualTo(500_000);
	}

	@Test
	void aLandlordIsRefusedAndAnonymousIsAskedToLogIn() throws Exception {
		s.buy(s.landlord, s.meter, "buy-1", 200_000).andExpect(status().isForbidden());
		mvc.perform(post("/api/v1/meters/" + s.meter + "/purchases").header("Idempotency-Key", "k")
			.contentType("application/json")
			.content("{\"amountKobo\": 200000}")).andExpect(status().isUnauthorized());
	}

	@Test
	void amountsOutsideTheLimitsAndAMissingKeyAreBadRequests() throws Exception {
		s.buy(s.tenant, s.meter, "buy-1", 9_999).andExpect(status().isBadRequest());
		s.buy(s.tenant, s.meter, "buy-2", 100_000_001).andExpect(status().isBadRequest());
		s.buy(s.tenant, s.meter, "buy-3", 10_000).andExpect(status().isCreated());
		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/purchases"), s.tenant)
			.content("{\"amountKobo\": 200000}")).andExpect(status().isBadRequest());
	}

	@Test
	void aQuoteShowsTheBreakdownAndChangesNothing() throws Exception {
		mvc.perform(authorised(get("/api/v1/meters/" + s.meter + "/purchase-quote?amountKobo=200000"), s.tenant))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.meterId").value(s.meter))
			.andExpect(jsonPath("$.amountKobo").value(200_000))
			.andExpect(jsonPath("$.vatBasisPoints").value(750))
			.andExpect(jsonPath("$.vatKobo").value(13_953))
			.andExpect(jsonPath("$.feeKobo").value(3_720))
			.andExpect(jsonPath("$.netKobo").value(182_327))
			.andExpect(jsonPath("$.energyWh").value(8_103))
			.andExpect(jsonPath("$.rateKoboPerKwh").value(22_500))
			.andExpect(jsonPath("$.allInKoboPerKwh").value(24_682))
			.andExpect(jsonPath("$.tariffVersionId").isNotEmpty());

		assertThat(walletKobo()).isEqualTo(500_000);
		assertThat(purchases()).isZero();
		// The quote and the purchase run the same calculator, so they agree to the watt-hour.
		s.buy(s.tenant, s.meter, "buy-1", 200_000).andExpect(jsonPath("$.energyWh").value(8_103));
	}

	@Test
	void aQuoteHasThePurchaseLimitsAndAccess() throws Exception {
		String quote = "/api/v1/meters/" + s.meter + "/purchase-quote";
		mvc.perform(authorised(get(quote + "?amountKobo=9999"), s.tenant)).andExpect(status().isBadRequest());
		mvc.perform(authorised(get(quote + "?amountKobo=100000001"), s.tenant)).andExpect(status().isBadRequest());
		mvc.perform(authorised(get(quote), s.tenant)).andExpect(status().isBadRequest());
		mvc.perform(authorised(get(quote + "?amountKobo=10000"), s.landlord)).andExpect(status().isForbidden());
		String neighbour = s.tenantOf(s.newUnit("Flat 2"));
		mvc.perform(authorised(get(quote + "?amountKobo=10000"), neighbour)).andExpect(status().isNotFound());

		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/suspend"), s.landlord))
			.andExpect(status().isOk());
		mvc.perform(authorised(get(quote + "?amountKobo=10000"), s.tenant))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("METER_NOT_OPERATIONAL"));
	}

	private long walletKobo() {
		return jdbc.queryForObject("""
				SELECT balance_kobo FROM ledger_accounts WHERE owner_id = ? AND type = 'TENANT_WALLET'
				""", Long.class, s.tenantId);
	}

	private long meterCreditWh() {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?::uuid", Long.class, s.meter);
	}

	private int purchases() {
		return jdbc.queryForObject("SELECT count(*) FROM energy_purchases WHERE meter_id = ?::uuid", Integer.class,
				s.meter);
	}

}
