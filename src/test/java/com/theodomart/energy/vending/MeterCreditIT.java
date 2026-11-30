package com.theodomart.energy.vending;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.CreditEntryView;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The meter credit ledger against the real schema: the balance and its entries always agree. */
@AutoConfigureMockMvc
class MeterCreditIT extends IntegrationTest {

	private static final String PASSWORD = "correct-horse-battery";

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final MeterCreditService credits;

	private final TransactionTemplate transactions;

	private UUID meter;

	@Autowired
	MeterCreditIT(MockMvc mvc, JdbcTemplate jdbc, MeterCreditService credits,
			PlatformTransactionManager transactionManager) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.credits = credits;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	@BeforeEach
	void aRegisteredMeter() throws Exception {
		String landlord = landlordToken();
		meter = UUID.fromString(JsonPath.read(mvc.perform(MockMvcRequestBuilders.post("/api/v1/meters")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + landlord)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"serialNumber\": \"SIM-%08X\", \"gatewayType\": \"SIMULATED\"}"
				.formatted(ThreadLocalRandom.current().nextInt())))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.id"));
	}

	@Test
	void everyChangeIsRecordedAndTheBalanceIsTheirSum() {
		apply(CreditEntryType.PURCHASE, 10_000, UUID.randomUUID());
		apply(CreditEntryType.CONSUMPTION, -12_500, UUID.randomUUID());
		CreditEntryView last = apply(CreditEntryType.ADJUSTMENT, 1_000, UUID.randomUUID());

		assertThat(last.balanceAfterWh()).isEqualTo(-1_500);
		assertThat(balance()).isEqualTo(-1_500);
		assertThat(jdbc.queryForObject("SELECT sum(delta_wh) FROM meter_credit_entries WHERE meter_id = ?",
				Long.class, meter))
			.isEqualTo(-1_500);
		assertThat(jdbc.queryForList(
				"SELECT balance_after_wh FROM meter_credit_entries WHERE meter_id = ? ORDER BY created_at, id",
				Long.class, meter))
			.containsExactly(10_000L, -2_500L, -1_500L);
	}

	@Test
	void theSameReferenceTwiceCreditsOnce() {
		UUID purchase = UUID.randomUUID();

		CreditEntryView first = apply(CreditEntryType.PURCHASE, 5_000, purchase);
		CreditEntryView again = apply(CreditEntryType.PURCHASE, 5_000, purchase);

		assertThat(again.entryId()).isEqualTo(first.entryId());
		assertThat(balance()).isEqualTo(5_000);
		assertThat(entries()).isOne();
	}

	@Test
	void concurrentRetriesOfOneReferenceCreditOnce() throws Exception {
		UUID purchase = UUID.randomUUID();

		List<Boolean> results = inParallel(8, () -> tryApply(CreditEntryType.PURCHASE, 5_000, purchase));

		assertThat(results).contains(true);
		assertThat(balance()).isEqualTo(5_000);
		assertThat(entries()).isOne();
	}

	@Test
	void concurrentChangesToOneMeterNeverLoseAnUpdate() throws Exception {
		int changes = 10;

		// Each caller retries its whole transaction on a lost version check, as the service's contract says.
		List<Boolean> results = inParallel(changes, () -> {
			UUID reading = UUID.randomUUID();
			for (int attempt = 0; attempt < 50; attempt++) {
				if (tryApply(CreditEntryType.CONSUMPTION, -100, reading)) {
					return true;
				}
			}
			return false;
		});

		assertThat(results).containsOnly(true);
		assertThat(balance()).isEqualTo(-100L * changes);
		assertThat(entries()).isEqualTo(changes);
		// Every entry saw a different balance: none was computed from a stale one.
		assertThat(jdbc.queryForList("SELECT balance_after_wh FROM meter_credit_entries WHERE meter_id = ?",
				Long.class, meter))
			.doesNotHaveDuplicates();
	}

	@Test
	void aChangeCannotBeMadeOutsideATransaction() {
		assertThatThrownBy(() -> credits.apply(command(CreditEntryType.PURCHASE, 1, UUID.randomUUID())))
			.isInstanceOf(IllegalTransactionStateException.class);
		assertThat(balance()).isZero();
	}

	@Test
	void entriesCanBeNeitherEditedNorDeleted() {
		apply(CreditEntryType.PURCHASE, 5_000, UUID.randomUUID());

		assertThatThrownBy(
				() -> jdbc.update("UPDATE meter_credit_entries SET delta_wh = 9 WHERE meter_id = ?", meter))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("append_only");
		assertThatThrownBy(() -> jdbc.update("DELETE FROM meter_credit_entries WHERE meter_id = ?", meter))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("append_only");
	}

	@Test
	void theDatabaseRefusesAChangeOfTheWrongSign() {
		assertThatThrownBy(() -> jdbc.update("""
				INSERT INTO meter_credit_entries (id, meter_id, type, delta_wh, balance_after_wh, reference_id, created_at)
				VALUES (?, ?, 'CONSUMPTION', 100, 100, ?, now())
				""", UUID.randomUUID(), meter, UUID.randomUUID())).isInstanceOf(DataAccessException.class)
			.hasMessageContaining("ck_meter_credit_entries_sign");
	}

	private CreditEntryView apply(CreditEntryType type, long wh, UUID reference) {
		return transactions.execute(status -> credits.apply(command(type, wh, reference)));
	}

	private boolean tryApply(CreditEntryType type, long wh, UUID reference) {
		try {
			apply(type, wh, reference);
			return true;
		}
		catch (OptimisticLockingFailureException ex) {
			return false;
		}
	}

	private CreditChangeCommand command(CreditEntryType type, long wh, UUID reference) {
		return new CreditChangeCommand(meter, type, Energy.ofWh(wh), reference);
	}

	private static List<Boolean> inParallel(int threads, Callable<Boolean> work) throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		List<Boolean> results = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
			List<Future<Boolean>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				futures.add(pool.submit(() -> {
					start.await();
					return work.call();
				}));
			}
			start.countDown();
			for (Future<Boolean> future : futures) {
				results.add(future.get());
			}
		}
		return results;
	}

	private long balance() {
		return jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter);
	}

	private int entries() {
		return jdbc.queryForObject("SELECT count(*) FROM meter_credit_entries WHERE meter_id = ?", Integer.class,
				meter);
	}

	private String landlordToken() throws Exception {
		String email = "landlord-" + UUID.randomUUID() + "@example.com";
		mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/register")
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"email": "%s", "phone": "%s", "password": "%s", "fullName": "Ada Obi"}
					""".formatted(email, "+234806" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000),
					PASSWORD)))
			.andExpect(status().isCreated());
		return JsonPath.read(mvc.perform(MockMvcRequestBuilders.post("/api/v1/auth/login")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, PASSWORD)))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.accessToken");
	}

}
