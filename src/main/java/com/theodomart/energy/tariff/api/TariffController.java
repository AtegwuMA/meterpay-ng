package com.theodomart.energy.tariff.api;

import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.common.web.PageResponse;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.tariff.service.NewTariffVersion;
import com.theodomart.energy.tariff.service.TariffService;
import com.theodomart.energy.tariff.service.TariffVersionView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.TARIFFS)
@RequestMapping("/api/v1/buildings/{buildingId}/tariffs")
@PreAuthorize("hasRole('LANDLORD')")
@Validated
public class TariffController {

	private final TariffService tariffs;

	public TariffController(TariffService tariffs) {
		this.tariffs = tariffs;
	}

	@PostMapping
	@Operation(summary = "Set a price",
			description = "Starts at effectiveFrom, or now if left out. Earlier prices stay as history.")
	@ApiResponse(responseCode = "201", description = "The new price", useReturnTypeSchema = true)
	@ApiErrors({ ErrorCode.DUPLICATE_RESOURCE, ErrorCode.TEMPORARILY_UNAVAILABLE })
	public ResponseEntity<TariffVersionView> addVersion(@AuthenticationPrincipal CurrentUser user,
			@PathVariable UUID buildingId, @Valid @RequestBody NewVersionRequest request) {
		TariffVersionView version = tariffs.addVersion(user.id(), buildingId,
				new NewTariffVersion(request.rateKoboPerKwh(), request.effectiveFrom(), request.planName()));
		return ResponseEntity.created(URI.create("/api/v1/buildings/" + buildingId + "/tariffs/" + version.id()))
			.body(version);
	}

	@PostMapping("/{versionId}/withdraw")
	@Operation(summary = "Withdraw a price before it starts")
	@ApiErrors({ ErrorCode.ILLEGAL_STATE_TRANSITION, ErrorCode.TEMPORARILY_UNAVAILABLE })
	public TariffVersionView withdrawVersion(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID buildingId,
			@PathVariable UUID versionId) {
		return tariffs.withdrawVersion(user.id(), buildingId, versionId);
	}

	@GetMapping
	@Operation(summary = "List a building's prices",
			description = "Past, current and scheduled.")
	public PageResponse<TariffVersionView> listVersions(@AuthenticationPrincipal CurrentUser user,
			@PathVariable UUID buildingId, @RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return PageResponse.from(tariffs.listVersions(user.id(), buildingId, page, size), v -> v);
	}

	record NewVersionRequest(@Schema(example = "22500") @NotNull @Positive Long rateKoboPerKwh,
			@Schema(example = "2027-01-01T00:00:00Z", description = "Now, if left out.") Instant effectiveFrom,
			@Schema(example = "Standard") @Size(max = 120) String planName) {
	}

}
