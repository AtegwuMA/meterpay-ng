package com.theodomart.energy.reporting.api;

import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.reporting.service.ConsumptionReportView;
import com.theodomart.energy.reporting.service.ReportService;
import com.theodomart.energy.reporting.service.RevenueReportView;
import com.theodomart.energy.security.service.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.YearMonth;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code period} is a month such as {@code 2026-12}, the current one if left out. */
@RestController
@Tag(name = ApiTags.REPORTS)
@RequestMapping("/api/v1/reports/buildings/{buildingId}")
@PreAuthorize("hasRole('LANDLORD')")
public class ReportController {

	private final ReportService reports;

	public ReportController(ReportService reports) {
		this.reports = reports;
	}

	@GetMapping("/consumption")
	@Operation(summary = "Get a building's consumption for a month",
			description = "Energy deducted from credit, in total and per unit.")
	public ConsumptionReportView consumption(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID buildingId,
			@Parameter(example = "2026-12", description = "A month in Lagos time. The current one if left out.")
			@RequestParam(required = false) YearMonth period) {
		return reports.consumption(user.id(), buildingId, period);
	}

	@GetMapping("/revenue")
	@Operation(summary = "Get a building's revenue for a month",
			description = "What tenants bought, and the landlord's share less refunds, in total and per unit.")
	public RevenueReportView revenue(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID buildingId,
			@Parameter(example = "2026-12", description = "A month in Lagos time. The current one if left out.")
			@RequestParam(required = false) YearMonth period) {
		return reports.revenue(user.id(), buildingId, period);
	}

}
