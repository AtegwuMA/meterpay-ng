package com.theodomart.energy.vending.api;

import com.theodomart.energy.common.domain.Money;
import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.common.web.PageResponse;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.security.service.RateLimit;
import com.theodomart.energy.security.service.RateLimiter;
import com.theodomart.energy.vending.service.PurchaseService;
import com.theodomart.energy.vending.service.PurchaseService.PurchaseResult;
import com.theodomart.energy.vending.service.PurchaseView;
import com.theodomart.energy.vending.service.QuoteView;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = ApiTags.VENDING)
@RequestMapping("/api/v1/meters/{meterId}")
@Validated
public class PurchaseController {

	/**
	 * ₦100, the same floor as a top-up (DESIGN 17). Well above the amount that rounds down to no energy at any
	 * realistic price, which the service still refuses on its own.
	 */
	static final long MIN_KOBO = 10_000;

	/** ₦1,000,000, the same cap as a top-up: a limit on what one mistake can move. */
	static final long MAX_KOBO = 100_000_000;

	private final PurchaseService purchases;

	private final RateLimiter limiter;

	public PurchaseController(PurchaseService purchases, RateLimiter limiter) {
		this.purchases = purchases;
		this.limiter = limiter;
	}

	/**
	 * 201 with the receipt for a new purchase; 200 with the same body when the key was used before for the same
	 * meter and amount. Only the unit's current tenant: anyone else gets a 404, a landlord a 403.
	 */
	@PostMapping("/purchases")
	@Operation(summary = "Buy energy for a meter",
			description = "Paid from the wallet. Only for the unit's current tenant.")
	@ApiResponse(responseCode = "201", description = "A new purchase, with its receipt", useReturnTypeSchema = true)
	@ApiResponse(responseCode = "200", description = "The first result of this Idempotency-Key again",
			useReturnTypeSchema = true)
	@ApiErrors({ ErrorCode.IDEMPOTENCY_KEY_REUSED, ErrorCode.INSUFFICIENT_WALLET_BALANCE,
			ErrorCode.METER_NOT_OPERATIONAL })
	@PreAuthorize("hasRole('TENANT')")
	public ResponseEntity<PurchaseView> purchase(@AuthenticationPrincipal CurrentUser user,
			@PathVariable UUID meterId,
			@Parameter(example = "3f0c9c5e-7a43-4b1c-9d0e-1f2a3b4c5d6e",
					description = "Your own choice, at most 255 characters: one per intended payment, reused on a retry.")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody PurchaseRequest request) {
		limiter.check(RateLimit.MONEY, user.id().toString());
		PurchaseResult result = purchases.purchase(user.id(), meterId, idempotencyKey,
				Money.ofKobo(request.amountKobo()));
		return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.purchase());
	}

	@GetMapping("/purchases")
	@Operation(summary = "List a meter's purchases",
			description = "Newest first, including those on meters it replaced. Its landlord sees every purchase, the "
					+ "current tenant only their own.")
	@PreAuthorize("hasAnyRole('LANDLORD', 'TENANT')")
	public PageResponse<PurchaseView> history(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId,
			@RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return PageResponse.from(purchases.history(user, meterId, page, size), p -> p);
	}

	/** Changes nothing. The same limits and access as a purchase; a landlord gets a 403. */
	@GetMapping("/purchase-quote")
	@Operation(summary = "See what an amount would buy",
			description = "Today's price and the same arithmetic as a purchase. Changes nothing.")
	@ApiErrors(ErrorCode.METER_NOT_OPERATIONAL)
	@PreAuthorize("hasRole('TENANT')")
	public QuoteView quote(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID meterId,
			@Parameter(example = "200000") @RequestParam @Min(MIN_KOBO) @Max(MAX_KOBO) long amountKobo) {
		return purchases.quote(user.id(), meterId, Money.ofKobo(amountKobo));
	}

	record PurchaseRequest(@Schema(example = "200000") @NotNull @Min(MIN_KOBO) @Max(MAX_KOBO) Long amountKobo) {
	}

}
