package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.service.MeterReplacementService;
import com.theodomart.energy.telemetry.service.MeterReplacementView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.METERS)
@RequestMapping("/api/v1/meters")
@Validated
public class MeterReplacementController {

	private final MeterReplacementService replacements;

	public MeterReplacementController(MeterReplacementService replacements) {
		this.replacements = replacements;
	}

	/** 201: the new meter is a new resource. */
	@PostMapping("/{meterId}/replace")
	@Operation(summary = "Replace a meter",
			description = "The old meter is retired and its credit moves to the new one.")
	@ApiResponse(responseCode = "201", description = "The new meter, with the credit on it", useReturnTypeSchema = true)
	@ApiErrors({ ErrorCode.DUPLICATE_RESOURCE, ErrorCode.ILLEGAL_STATE_TRANSITION })
	@PreAuthorize("hasRole('LANDLORD')")
	public ResponseEntity<MeterReplacementView> replace(@AuthenticationPrincipal CurrentUser user,
			@PathVariable UUID meterId, @Valid @RequestBody ReplaceMeterRequest request) {
		MeterReplacementView view = replacements.replace(user.id(), meterId,
				new RegisterMeterCommand(request.serialNumber(), request.gatewayType(), request.externalDeviceId(),
						request.lowCreditThresholdWh()));
		return ResponseEntity.created(URI.create("/api/v1/meters/" + view.meter().id())).body(view);
	}

	record ReplaceMeterRequest(@Schema(example = "MTR-000123") @NotBlank @Size(max = 40) String serialNumber,
			@Schema(allowableValues = { "SIMULATED", "TUYA" })
			@NotNull @Pattern(regexp = "SIMULATED|TUYA", message = "must be SIMULATED or TUYA") String gatewayType,
			@Schema(description = "The vendor's id for the device. Not needed for a simulated meter.")
			@Size(max = 100) String externalDeviceId,
			@Schema(example = "5000", description = "Below this the tenant is warned. A default applies if left out.")
			@PositiveOrZero Long lowCreditThresholdWh) {
	}

}
