package com.theodomart.energy.identity.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// No policy on the current password: it is only right or wrong. The new one follows the same rules as registration.
public record ChangePasswordRequest(
		@Schema(example = "correct-horse-battery") @NotBlank @Size(max = 256) String currentPassword,
		@Schema(example = "a-longer-better-password") @NotBlank @Size(min = 10, max = 72) String newPassword) {

	@Override
	public String toString() {
		return "ChangePasswordRequest[redacted]";
	}

}
