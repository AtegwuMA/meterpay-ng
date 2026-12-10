package com.theodomart.energy.vending;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.ledger.service.AccountRef;
import com.theodomart.energy.ledger.service.EntryType;
import com.theodomart.energy.ledger.service.JournalEntryCommand;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.ledger.service.PostingLine;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * A landlord with a priced building, a unit with a meter, and a tenant living there, built through the API as a real
 * landlord and tenant would. Every name is unique, because integration tests share one database.
 */
final class PurchaseScenario {

	static final String PASSWORD = "correct-horse-battery";

	/** DESIGN 6.4: ₦225/kWh. With VAT 7.5% and the 2% fee from config, ₦2,000 buys 8,103 Wh. */
	static final long RATE_KOBO_PER_KWH = 22_500;

	private final MockMvc mvc;

	private final LedgerService ledger;

	final String landlord;

	final String building;

	final String unit;

	final String meter;

	final String tenant;

	final UUID tenantId;

	PurchaseScenario(MockMvc mvc, LedgerService ledger) throws Exception {
		this.mvc = mvc;
		this.ledger = ledger;
		this.landlord = register(null);
		this.building = idOf(mvc.perform(authorised(post("/api/v1/buildings"), landlord).content("""
				{"name": "Sunrise Court", "address": "12 Allen Avenue", "state": "Lagos", "lga": "Ikeja"}
				""")).andExpect(status().isCreated()));
		this.unit = newUnit("Flat 1");
		this.meter = installedMeter(unit);
		this.tenant = tenantOf(unit);
		this.tenantId = UUID.fromString(JsonPath.read(mvc.perform(authorised(get("/api/v1/me"), tenant))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.id"));
	}

	void priced() throws Exception {
		mvc.perform(authorised(post("/api/v1/buildings/" + building + "/tariffs"), landlord)
			.content("{\"rateKoboPerKwh\": " + RATE_KOBO_PER_KWH + "}")).andExpect(status().isCreated());
	}

	/** Money in the tenant's wallet, as a confirmed top-up would put it there. */
	void fund(long kobo) {
		fund(tenantId, kobo);
	}

	void fund(UUID tenantId, long kobo) {
		ledger.post(new JournalEntryCommand(EntryType.WALLET_TOPUP, "test-topup:" + UUID.randomUUID(), null, null,
				"Test top-up", List.of(PostingLine.debit(AccountRef.gatewayClearing(), Money.ofKobo(kobo)),
						PostingLine.credit(AccountRef.tenantWallet(tenantId), Money.ofKobo(kobo)))));
	}

	ResultActions buy(String token, String meterId, String key, long kobo) throws Exception {
		return mvc.perform(authorised(post("/api/v1/meters/" + meterId + "/purchases"), token)
			.header("Idempotency-Key", key)
			.content("{\"amountKobo\": " + kobo + "}"));
	}

	String newUnit(String label) throws Exception {
		return idOf(mvc.perform(authorised(post("/api/v1/buildings/" + building + "/units"), landlord)
			.content("{\"label\": \"" + label + "\"}")).andExpect(status().isCreated()));
	}

	String installedMeter(String unitId) throws Exception {
		String id = idOf(mvc.perform(authorised(post("/api/v1/meters"), landlord).content("""
				{"serialNumber": "SIM-%s", "gatewayType": "SIMULATED"}
				""".formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated()));
		mvc.perform(authorised(put("/api/v1/meters/" + id + "/unit"), landlord)
			.content("{\"unitId\": \"" + unitId + "\"}")).andExpect(status().isOk());
		return id;
	}

	String tenantOf(String unitId) throws Exception {
		String code = JsonPath.read(mvc.perform(authorised(post("/api/v1/units/" + unitId + "/invites"), landlord))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.code");
		return register(code);
	}

	private String register(String inviteCode) throws Exception {
		String email = "user-" + UUID.randomUUID() + "@example.com";
		String invite = inviteCode == null ? "" : ", \"inviteCode\": \"" + inviteCode + "\"";
		mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "%s", "phone": "+234803%d", "password": "%s", "fullName": "Tolu Ade"%s}
				""".formatted(email, ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000), PASSWORD, invite)))
			.andExpect(status().isCreated());
		return JsonPath.read(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
			.content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, PASSWORD)))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.accessToken");
	}

	static MockHttpServletRequestBuilder authorised(MockHttpServletRequestBuilder request, String token) {
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
	}

	static String idOf(ResultActions created) throws Exception {
		return JsonPath.read(created.andReturn().getResponse().getContentAsString(), "$.id");
	}

}
