package com.theodomart.energy.identity.api;

import com.theodomart.energy.common.web.ClientIp;
import com.theodomart.energy.identity.domain.User;
import com.theodomart.energy.identity.service.IdentityService;
import com.theodomart.energy.identity.service.RegisterCommand;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.security.service.RateLimit;
import com.theodomart.energy.security.service.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Validated
public class AuthController {

	private final IdentityService identity;

	private final RateLimiter limiter;

	public AuthController(IdentityService identity, RateLimiter limiter) {
		this.identity = identity;
		this.limiter = limiter;
	}

	@PostMapping("/auth/register")
	public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request,
			HttpServletRequest http) {
		limiter.check(RateLimit.REGISTER, ClientIp.of(http));
		var command = new RegisterCommand(request.email(), request.phone(), request.password(), request.fullName());
		var user = request.inviteCode() == null ? identity.registerLandlord(command)
				: identity.registerTenant(command, request.inviteCode());
		return ResponseEntity.created(URI.create("/api/v1/me")).body(UserResponse.from(user));
	}

	@PostMapping("/auth/login")
	public TokenResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
		// The normalised email, as the account is looked up by it: a change of case is not a new allowance.
		limiter.check(RateLimit.LOGIN, ClientIp.of(http), User.normaliseEmail(request.email()));
		return TokenResponse.from(identity.login(request.email(), request.password()));
	}

	@PostMapping("/auth/refresh")
	public TokenResponse refresh(@Valid @RequestBody RefreshRequest request, HttpServletRequest http) {
		limiter.check(RateLimit.REFRESH, ClientIp.of(http));
		return TokenResponse.from(identity.refresh(request.refreshToken()));
	}

	/**
	 * Ends this device's session by revoking its refresh token family. 204 whatever happened, so the response
	 * never reveals whether a token existed. The access token stays valid until it expires (at most 15 min).
	 */
	@PostMapping("/auth/logout")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void logout(@AuthenticationPrincipal CurrentUser currentUser, @Valid @RequestBody RefreshRequest request) {
		identity.logout(currentUser.id(), request.refreshToken());
	}

	@GetMapping("/me")
	public UserResponse me(@AuthenticationPrincipal CurrentUser currentUser) {
		return UserResponse.from(identity.currentUser(currentUser.id()));
	}

}
