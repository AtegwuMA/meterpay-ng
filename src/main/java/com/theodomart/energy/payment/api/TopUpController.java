package com.theodomart.energy.payment.api;

import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.payment.service.TopUpService;
import com.theodomart.energy.payment.service.TopUpService.StartedTopUp;
import com.theodomart.energy.payment.service.TopUpView;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.security.service.RateLimit;
import com.theodomart.energy.security.service.RateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.WALLET)
@RequestMapping("/api/v1/wallet/top-ups")
@PreAuthorize("hasRole('TENANT')")
@Validated
public class TopUpController {

	/** ₦100: small top-ups cost the platform a gateway fee out of all proportion to the amount. */
	static final long MIN_KOBO = 10_000;

	/** ₦1,000,000: well beyond any month of electricity for a flat, and a cap on what one mistake can move. */
	static final long MAX_KOBO = 100_000_000;

	private final TopUpService topUps;

	private final RateLimiter limiter;

	public TopUpController(TopUpService topUps, RateLimiter limiter) {
		this.topUps = topUps;
		this.limiter = limiter;
	}

	/** 201 for a new top-up; 200 with the same body when the key was used before for the same amount. */
	@PostMapping
	@Operation(summary = "Start a top-up",
			description = "Send the tenant to authorizationUrl to pay. The wallet is credited once Paystack "
					+ "confirms.")
	@ApiResponse(responseCode = "201", description = "A new top-up", useReturnTypeSchema = true)
	@ApiResponse(responseCode = "200", description = "The first result of this Idempotency-Key again",
			useReturnTypeSchema = true)
	@ApiErrors({ ErrorCode.IDEMPOTENCY_KEY_REUSED, ErrorCode.PAYMENT_GATEWAY_ERROR })
	public ResponseEntity<TopUpView> start(@AuthenticationPrincipal CurrentUser user,
			@Parameter(example = "3f0c9c5e-7a43-4b1c-9d0e-1f2a3b4c5d6e",
					description = "Your own choice, at most 255 characters: one per intended payment, reused on a retry.")
			@RequestHeader("Idempotency-Key") String idempotencyKey, @Valid @RequestBody TopUpRequest request) {
		limiter.check(RateLimit.MONEY, user.id().toString());
		StartedTopUp started = topUps.start(user.id(), idempotencyKey, Money.ofKobo(request.amountKobo()));
		return ResponseEntity.status(started.created() ? HttpStatus.CREATED : HttpStatus.OK).body(started.topUp());
	}

	/** Owner only: another tenant's top-up is a 404. Asks Paystack first while the payment is still pending. */
	@GetMapping("/{intentId}")
	@Operation(summary = "Get a top-up",
			description = "Asks Paystack first while the payment is pending, so call it when the tenant returns "
					+ "from paying.")
	public TopUpView status(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID intentId) {
		return topUps.status(user.id(), intentId);
	}

	record TopUpRequest(@Schema(example = "500000") @NotNull @Min(MIN_KOBO) @Max(MAX_KOBO) Long amountKobo) {
	}

}
