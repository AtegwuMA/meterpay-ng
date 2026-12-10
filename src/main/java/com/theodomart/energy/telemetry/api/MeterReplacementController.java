package com.theodomart.energy.telemetry.api;

import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.telemetry.service.MeterReplacementService;
import com.theodomart.energy.telemetry.service.MeterReplacementView;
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
@RequestMapping("/api/v1/meters")
@Validated
public class MeterReplacementController {

	private final MeterReplacementService replacements;

	public MeterReplacementController(MeterReplacementService replacements) {
		this.replacements = replacements;
	}

	/** 201: the new meter is a new resource. */
	@PostMapping("/{meterId}/replace")
	@PreAuthorize("hasRole('LANDLORD')")
	public ResponseEntity<MeterReplacementView> replace(@AuthenticationPrincipal CurrentUser user,
			@PathVariable UUID meterId, @Valid @RequestBody ReplaceMeterRequest request) {
		MeterReplacementView view = replacements.replace(user.id(), meterId,
				new RegisterMeterCommand(request.serialNumber(), request.gatewayType(), request.externalDeviceId(),
						request.lowCreditThresholdWh()));
		return ResponseEntity.created(URI.create("/api/v1/meters/" + view.meter().id())).body(view);
	}

	record ReplaceMeterRequest(@NotBlank @Size(max = 40) String serialNumber,
			@NotNull @Pattern(regexp = "SIMULATED|TUYA", message = "must be SIMULATED or TUYA") String gatewayType,
			@Size(max = 100) String externalDeviceId, @PositiveOrZero Long lowCreditThresholdWh) {
	}

}
