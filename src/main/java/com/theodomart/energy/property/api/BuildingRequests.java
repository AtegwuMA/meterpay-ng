package com.theodomart.energy.property.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request bodies for the building and unit endpoints. */
final class BuildingRequests {

	private BuildingRequests() {
	}

	record CreateBuilding(@Schema(example = "Sunrise Court") @NotBlank @Size(max = 120) String name,
			@Schema(example = "12 Allen Avenue") @NotBlank @Size(max = 300) String address,
			@Schema(example = "Lagos") @NotBlank @Size(max = 60) String state,
			@Schema(example = "Ikeja") @NotBlank @Size(max = 100) String lga) {
	}

	/** PATCH: every field optional. A present field must not be blank (checked by the entity). */
	record UpdateBuilding(@Schema(example = "Sunrise Court Annex") @Size(max = 120) String name, @Size(max = 300) String address,
			@Size(max = 60) String state, @Size(max = 100) String lga) {
	}

	record CreateUnit(@Schema(example = "Flat 1") @NotBlank @Size(max = 50) String label) {
	}

}
