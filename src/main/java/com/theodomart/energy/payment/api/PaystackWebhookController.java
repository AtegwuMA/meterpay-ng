package com.theodomart.energy.payment.api;

import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.openapi.ApiErrors;
import com.theodomart.energy.common.openapi.ApiTags;
import com.theodomart.energy.payment.service.PaystackWebhookService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Called by Paystack, not by a user, so there is no token: the signature is the authentication (DESIGN 11). The
 * path is open in SecurityConfig.
 */
@RestController
@Tag(name = ApiTags.WEBHOOKS)
@RequestMapping("/api/v1/webhooks/paystack")
public class PaystackWebhookController {

	static final String SIGNATURE_HEADER = "x-paystack-signature";

	private final PaystackWebhookService webhooks;

	public PaystackWebhookController(PaystackWebhookService webhooks) {
		this.webhooks = webhooks;
	}

	/** The body as bytes, never as a parsed object: re-serialised JSON would not match the signature. */
	@PostMapping
	@Operation(summary = "Receive a Paystack event",
			description = "Authenticated by the signature of the raw body, not by a token. A repeat of an event is "
					+ "accepted and does nothing.")
	@ApiErrors(ErrorCode.UNAUTHENTICATED)
	@SecurityRequirements
	public ResponseEntity<Void> receive(@RequestBody(required = false) byte[] body,
			@RequestHeader(name = SIGNATURE_HEADER, required = false) String signature) {
		webhooks.receive(body, signature);
		return ResponseEntity.ok().build();
	}

}
