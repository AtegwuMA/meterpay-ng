package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryType;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Credit enforcement around cutoff (DESIGN 7.2). The zero-credit cutoff itself arrives with telemetry (M6). */
@AutoConfigureMockMvc
class CutoffIT extends IntegrationTest {

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private final MeterCreditService credits;

	private final TransactionTemplate transactions;

	@Autowired
	CutoffIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger, MeterCreditService credits,
			PlatformTransactionManager transactionManager) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.credits = credits;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	/**
	 * A suspension leaves the power on and readings keep deducting (DESIGN 17.9), so a meter can run out of credit
	 * while suspended. Resuming it to ACTIVE would give free power: it resumes to CUTOFF instead.
	 */
	@Test
	void creditExhaustedWhileSuspendedResumesToCutoff() throws Exception {
		PurchaseScenario s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(100_000);
		UUID meter = UUID.fromString(s.meter);
		jdbc.update("UPDATE meters SET status = 'ACTIVE' WHERE id = ?", meter);
		s.buy(s.tenant, s.meter, "buy-1", 100_000).andExpect(status().isCreated());
		long credit = jdbc.queryForObject("SELECT credit_balance_wh FROM meters WHERE id = ?", Long.class, meter);

		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/suspend"), s.landlord))
			.andExpect(status().isOk());
		// What readings will do from M6: deduct consumption from a suspended meter, past zero.
		transactions.executeWithoutResult(tx -> credits.apply(
				new CreditChangeCommand(meter, CreditEntryType.CONSUMPTION, Energy.ofWh(-(credit + 120)), UUID.randomUUID())));

		mvc.perform(authorised(post("/api/v1/meters/" + s.meter + "/resume"), s.landlord))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("CUTOFF"))
			.andExpect(jsonPath("$.creditBalanceWh").value(-120));
		assertThat(jdbc.queryForObject("SELECT status_before_suspension FROM meters WHERE id = ?", String.class, meter))
			.isNull();
	}

}
