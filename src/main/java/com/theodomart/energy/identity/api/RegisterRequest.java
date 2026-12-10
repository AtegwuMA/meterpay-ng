package com.theodomart.energy.identity.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(@Schema(example = "ada@example.com") @NotBlank @Email @Size(max = 254) String email,
		@Schema(example = "+2348031234567") @NotBlank @Size(max = 32) String phone,
		// Max 72: BCrypt ignores anything past 72 bytes. The service also checks bytes, since one character can
		// take up to 4 bytes in UTF-8.
		@Schema(example = "correct-horse-battery") @NotBlank @Size(min = 10, max = 72) String password,
		@Schema(example = "Ada Obi") @NotBlank @Size(max = 200) String fullName,
		// Present: a tenant joining a unit. Absent: a landlord signing up. Clients never choose a role.
		@Schema(description = "From the landlord. Leave out to register as a landlord.")
		@Size(min = 10, max = 32) String inviteCode) {

	@Override
	public String toString() {
		return "RegisterRequest[redacted]";
	}

}
