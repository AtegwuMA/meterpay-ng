package com.theodomart.energy.alerting.api;

import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.AlertView;
import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.common.web.PageResponse;
import com.theodomart.energy.security.service.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A landlord's alerts about their meters (DESIGN 9). Someone else's alert is a 404. */
@RestController
@Tag(name = ApiTags.ALERTS)
@RequestMapping("/api/v1/alerts")
@PreAuthorize("hasRole('LANDLORD')")
@Validated
public class AlertController {

	private final AlertService alerts;

	public AlertController(AlertService alerts) {
		this.alerts = alerts;
	}

	@GetMapping
	@Operation(summary = "List alerts about your meters",
			description = "Newest first. Leave status out for all of them.")
	public PageResponse<AlertView> list(@AuthenticationPrincipal CurrentUser user,
			@Parameter(schema = @Schema(allowableValues = { "OPEN", "ACKNOWLEDGED", "RESOLVED" }))
			@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return PageResponse.from(alerts.list(user.id(), status, page, size), a -> a);
	}

	@PostMapping("/{alertId}/acknowledge")
	@Operation(summary = "Acknowledge an alert",
			description = "Someone is on it. Repeating it changes nothing.")
	@ApiErrors(ErrorCode.ILLEGAL_STATE_TRANSITION)
	public AlertView acknowledge(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID alertId) {
		return alerts.acknowledge(user.id(), alertId);
	}

	@PostMapping("/{alertId}/resolve")
	@Operation(summary = "Resolve an alert",
			description = "Final. Repeating it changes nothing.")
	public AlertView resolve(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID alertId) {
		return alerts.resolve(user.id(), alertId);
	}

}
