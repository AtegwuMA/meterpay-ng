package com.theodomart.energy.identity.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// No password length rules here: login must not reveal the password policy, only "right or wrong".
public record LoginRequest(@Schema(example = "ada@example.com") @NotBlank @Size(max = 254) String email,
		@Schema(example = "correct-horse-battery") @NotBlank @Size(max = 256) String password) {

	@Override
	public String toString() {
		return "LoginRequest[redacted]";
	}

}
