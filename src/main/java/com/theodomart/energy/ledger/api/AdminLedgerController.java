package com.theodomart.energy.ledger.api;

import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.ledger.service.TrialBalanceView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.ADMIN)
@RequestMapping("/api/v1/admin/ledger")
@PreAuthorize("hasRole('ADMIN')")
@Validated
public class AdminLedgerController {

	private final LedgerService ledger;

	public AdminLedgerController(LedgerService ledger) {
		this.ledger = ledger;
	}

	@GetMapping("/trial-balance")
	@Operation(summary = "Get the trial balance",
			description = "Every account type, both sides of the books, and whether they balance.")
	public TrialBalanceView trialBalance() {
		return ledger.trialBalance();
	}

}
