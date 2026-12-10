package com.theodomart.energy.meter.api;

import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.TenantTenancyView;
import com.theodomart.energy.security.service.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** In the meter module, not identity: meter already depends on property, and the reverse would be a cycle (DESIGN 17). */
@RestController
@Tag(name = ApiTags.PROPERTY)
@RequestMapping("/api/v1/me/tenancies")
@Validated
public class TenantTenancyController {

	private final MeterService meters;

	public TenantTenancyController(MeterService meters) {
		this.meters = meters;
	}

	@GetMapping
	@Operation(summary = "List the units you live in",
			description = "Active tenancies only, each with its meter, or null if none is installed.")
	@PreAuthorize("hasRole('TENANT')")
	public TenantTenanciesResponse list(@AuthenticationPrincipal CurrentUser user) {
		return new TenantTenanciesResponse(meters.listTenancies(user.id()));
	}

	/** An object, not a bare array, so fields such as paging can be added later without breaking clients. */
	record TenantTenanciesResponse(List<TenantTenancyView> tenancies) {
	}

}
