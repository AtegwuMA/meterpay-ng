package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.ledger.service.InsufficientWalletBalanceException;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.vending.service.PurchaseService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class ConcurrentPurchaseIT extends IntegrationTest {

	private static final int PURCHASES = 20;

	private static final long EACH_KOBO = 100_000;

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private final PurchaseService purchases;

	@Autowired
	ConcurrentPurchaseIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger, PurchaseService purchases) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.purchases = purchases;
	}

	/**
	 * 20 purchases at once against a wallet that can pay for 10, split over two meters so they contend for the wallet
	 * itself and not only for one meter's lock.
	 */
	@Test
	void parallelPurchasesNeverOverdrawWallet() throws Exception {
		PurchaseScenario s = new PurchaseScenario(mvc, ledger);
		s.priced();
		String secondMeter = s.installedMeter(s.newUnit("Flat 2"));
		joinSecondUnit(s, secondMeter);
		s.fund(EACH_KOBO * PURCHASES / 2);
		List<UUID> meters = List.of(UUID.fromString(s.meter), UUID.fromString(secondMeter));

		CountDownLatch start = new CountDownLatch(1);
		List<Future<String>> outcomes = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(PURCHASES)) {
			for (int i = 0; i < PURCHASES; i++) {
				UUID meter = meters.get(i % 2);
				String key = "parallel-" + i;
				outcomes.add(pool.submit(() -> {
					start.await();
					try {
						purchases.purchase(s.tenantId, meter, key, Money.ofKobo(EACH_KOBO));
						return "bought";
					}
					catch (InsufficientWalletBalanceException ex) {
						return "short";
					}
				}));
			}
			start.countDown();
			List<String> results = new ArrayList<>();
			for (Future<String> outcome : outcomes) {
				results.add(outcome.get());
			}

			// Purchases queue on the wallet's row lock rather than failing, so exactly as many succeed as it can pay.
			assertThat(results).filteredOn("bought"::equals).hasSize(PURCHASES / 2);
			assertThat(results).filteredOn("short"::equals).hasSize(PURCHASES / 2);
		}

		assertThat(jdbc.queryForObject(
				"SELECT balance_kobo FROM ledger_accounts WHERE owner_id = ? AND type = 'TENANT_WALLET'", Long.class,
				s.tenantId))
			.isZero();
		assertThat(jdbc.queryForObject("SELECT coalesce(sum(amount_kobo), 0) FROM energy_purchases WHERE tenant_id = ?",
				Long.class, s.tenantId))
			.isEqualTo(EACH_KOBO * PURCHASES / 2);
		// Each meter's credit is exactly the energy of its own purchases, and its entries agree.
		for (UUID meter : meters) {
			long bought = jdbc.queryForObject(
					"SELECT coalesce(sum(energy_wh), 0) FROM energy_purchases WHERE meter_id = ?", Long.class, meter);
			assertThat(jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter))
				.isEqualTo(bought);
			assertThat(jdbc.queryForObject(
					"SELECT coalesce(sum(delta_wh), 0) FROM meter_credit_entries WHERE meter_id = ?", Long.class,
					meter))
				.isEqualTo(bought);
		}
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM outbox_events e JOIN energy_purchases p ON p.id = e.aggregate_id
				WHERE p.tenant_id = ? AND e.event_type = 'EnergyPurchased'
				""", Integer.class, s.tenantId)).isEqualTo(PURCHASES / 2);
	}

	/** The same tenant also rents the second flat (DESIGN 17.2), so one wallet pays for both meters. */
	private void joinSecondUnit(PurchaseScenario s, String secondMeter) throws Exception {
		String unit = JsonPath.read(mvc
			.perform(authorised(get("/api/v1/meters/" + secondMeter), s.landlord))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.unitId");
		String code = JsonPath.read(mvc.perform(authorised(post("/api/v1/units/" + unit + "/invites"), s.landlord))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.code");
		mvc.perform(authorised(post("/api/v1/tenancies/redeem"), s.tenant).content("{\"inviteCode\": \"" + code + "\"}"))
			.andExpect(status().isCreated());
	}

}
