package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.service.ReadingHistoryService;
import com.theodomart.energy.telemetry.service.ReadingHistoryView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.METERS)
@RequestMapping("/api/v1/meters")
public class MeterReadingController {

	private final ReadingHistoryService history;

	public MeterReadingController(ReadingHistoryService history) {
		this.history = history;
	}

	/** {@code from} and {@code to} are ISO-8601 instants, such as {@code 2026-12-01T00:00:00Z}. */
	@GetMapping("/{meterId}/readings")
	@Operation(summary = "List a meter's readings",
			description = "Oldest first, at most 31 days at a time. from is included, to is not.")
	@PreAuthorize("hasAnyRole('LANDLORD', 'TENANT')")
	public ReadingHistoryView readings(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId,
			@RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant from,
			@RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) Instant to) {
		return history.history(user, meterId, from, to);
	}

}
