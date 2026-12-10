package com.theodomart.energy.meter.api;

import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.security.service.CurrentUser;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.METERS)
@RequestMapping("/api/v1/meters")
@Validated
public class MeterController {

	private final MeterService meters;

	public MeterController(MeterService meters) {
		this.meters = meters;
	}

	@PostMapping
	@Operation(summary = "Register a meter",
			description = "It belongs to you but is on no unit yet.")
	@ApiResponse(responseCode = "201", description = "The new meter", useReturnTypeSchema = true)
	@ApiErrors(ErrorCode.DUPLICATE_RESOURCE)
	@PreAuthorize("hasRole('LANDLORD')")
	public ResponseEntity<MeterView> register(@AuthenticationPrincipal CurrentUser user,
			@Valid @RequestBody RegisterMeterRequest request) {
		MeterView meter = meters.register(user.id(), new RegisterMeterCommand(request.serialNumber(),
				request.gatewayType(), request.externalDeviceId(), request.lowCreditThresholdWh()));
		return ResponseEntity.created(URI.create("/api/v1/meters/" + meter.id())).body(meter);
	}

	@PutMapping("/{meterId}/unit")
	@Operation(summary = "Put a meter on a unit",
			description = "A meter never moves. To change the device on a unit, replace it.")
	@ApiErrors({ ErrorCode.DUPLICATE_RESOURCE, ErrorCode.ILLEGAL_STATE_TRANSITION })
	@PreAuthorize("hasRole('LANDLORD')")
	public MeterView assignToUnit(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId,
			@Valid @RequestBody AssignUnitRequest request) {
		return meters.assignToUnit(user.id(), meterId, request.unitId());
	}

	@GetMapping("/{meterId}")
	@Operation(summary = "Get a meter",
			description = "For its landlord and the unit's current tenant.")
	@PreAuthorize("hasAnyRole('LANDLORD', 'TENANT')")
	public MeterView get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId) {
		return meters.get(user, meterId);
	}

	@PostMapping("/{meterId}/suspend")
	@Operation(summary = "Suspend a meter",
			description = "It takes no purchases until it is resumed.")
	@ApiErrors(ErrorCode.ILLEGAL_STATE_TRANSITION)
	@PreAuthorize("hasRole('LANDLORD')")
	public MeterView suspend(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId) {
		return meters.suspend(user.id(), meterId);
	}

	@PostMapping("/{meterId}/resume")
	@Operation(summary = "Resume a suspended meter")
	@ApiErrors(ErrorCode.ILLEGAL_STATE_TRANSITION)
	@PreAuthorize("hasRole('LANDLORD')")
	public MeterView resume(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId) {
		return meters.resume(user.id(), meterId);
	}

	@PostMapping("/{meterId}/clear-tamper")
	@Operation(summary = "Clear a tamper warning",
			description = "After checking the meter in person.")
	@ApiErrors(ErrorCode.ILLEGAL_STATE_TRANSITION)
	@PreAuthorize("hasRole('LANDLORD')")
	public MeterView clearTamper(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId) {
		return meters.clearTamper(user.id(), meterId);
	}

	record RegisterMeterRequest(@Schema(example = "MTR-000123") @NotBlank @Size(max = 40) String serialNumber,
			@Schema(allowableValues = { "SIMULATED", "TUYA" })
			@NotNull @Pattern(regexp = "SIMULATED|TUYA", message = "must be SIMULATED or TUYA") String gatewayType,
			@Schema(description = "The vendor's id for the device. Not needed for a simulated meter.")
			@Size(max = 100) String externalDeviceId,
			@Schema(example = "5000", description = "Below this the tenant is warned. A default applies if left out.")
			@PositiveOrZero Long lowCreditThresholdWh) {
	}

	record AssignUnitRequest(@NotNull UUID unitId) {
	}

}
