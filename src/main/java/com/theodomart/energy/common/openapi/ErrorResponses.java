package com.theodomart.energy.common.openapi;

import com.theodomart.energy.common.error.ErrorCode;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.method.HandlerMethod;

/**
 * Gives every operation its error responses (DESIGN 10). What the method already says decides most of them, so they
 * cannot be forgotten on a new endpoint; {@link ApiErrors} adds the rest.
 */
class ErrorResponses implements OperationCustomizer {

	static final String PROBLEM = "Problem";

	private static final String PROBLEM_JSON = org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	@Override
	public Operation customize(Operation operation, HandlerMethod method) {
		Map<HttpStatus, List<ErrorCode>> byStatus = errorsOf(operation, method).stream()
			.collect(Collectors.groupingBy(ErrorCode::status, TreeMap::new, Collectors.toList()));
		byStatus.forEach((status, codes) -> operation.getResponses()
			.addApiResponse(Integer.toString(status.value()), response(status, codes)));
		return operation;
	}

	private static Set<ErrorCode> errorsOf(Operation operation, HandlerMethod method) {
		Set<ErrorCode> errors = EnumSet.of(ErrorCode.RATE_LIMITED, ErrorCode.INTERNAL_ERROR);
		boolean hasParameters = operation.getParameters() != null && !operation.getParameters().isEmpty();
		if (hasParameters || operation.getRequestBody() != null) {
			errors.add(ErrorCode.VALIDATION_FAILED);
		}
		if (hasParameters && operation.getParameters().stream().anyMatch(p -> "path".equals(p.getIn()))) {
			errors.add(ErrorCode.NOT_FOUND);
		}
		if (!isPublic(method)) {
			errors.add(ErrorCode.UNAUTHENTICATED);
			if (!method.hasMethodAnnotation(GetMapping.class)) {
				errors.add(ErrorCode.CONCURRENT_MODIFICATION);
			}
		}
		if (find(method, PreAuthorize.class) != null) {
			errors.add(ErrorCode.FORBIDDEN);
		}
		ApiErrors declared = method.getMethodAnnotation(ApiErrors.class);
		if (declared != null) {
			errors.addAll(Arrays.asList(declared.value()));
		}
		return errors;
	}

	/** An empty {@code @SecurityRequirements} is how an endpoint says it needs no token. */
	static boolean isPublic(HandlerMethod method) {
		return method.hasMethodAnnotation(SecurityRequirements.class);
	}

	/** On the method, or else on its controller. */
	static <A extends Annotation> A find(HandlerMethod method, Class<A> type) {
		A onMethod = method.getMethodAnnotation(type);
		return onMethod != null ? onMethod : AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), type);
	}

	private static ApiResponse response(HttpStatus status, List<ErrorCode> codes) {
		MediaType problem = new MediaType().schema(new Schema<>().$ref(Components.COMPONENTS_SCHEMAS_REF + PROBLEM));
		codes.forEach(code -> problem.addExamples(code.name(),
				new Example().$ref("#/components/examples/" + code.name())));
		ApiResponse response = new ApiResponse()
			.description(codes.stream().map(ErrorCode::title).collect(Collectors.joining(", or ")))
			.content(new Content().addMediaType(PROBLEM_JSON, problem));
		if (status == HttpStatus.TOO_MANY_REQUESTS) {
			response.addHeaderObject("Retry-After",
					new Header().description("Seconds to wait before trying again").schema(new IntegerSchema()));
		}
		return response;
	}

	/** RFC 9457 with our own {@code code}, {@code traceId} and {@code errors}. */
	static Schema<?> problemSchema() {
		StringSchema code = new StringSchema();
		code.description("What went wrong. Branch on this, never on title or detail: codes do not change.");
		Arrays.stream(ErrorCode.values()).map(Enum::name).forEach(code::addEnumItem);
		Schema<?> fieldError = new ObjectSchema().addProperty("field", new StringSchema().example("amountKobo"))
			.addProperty("message", new StringSchema().example("must not be null"));
		return new ObjectSchema().description("Every error response (RFC 9457).")
			.addProperty("type", new StringSchema().format("uri").description("Identifies the kind of problem."))
			.addProperty("title", new StringSchema())
			.addProperty("status", new IntegerSchema())
			.addProperty("detail", new StringSchema().description("For a person to read."))
			.addProperty("instance", new StringSchema().format("uri").description("The path that was called."))
			.addProperty("code", code)
			.addProperty("traceId",
					new StringSchema().description("The request's X-Correlation-Id. Quote it when asking for help."))
			.addProperty("errors",
					new ArraySchema().items(fieldError).description("The fields at fault, when validation found any."))
			.required(List.of("type", "title", "status", "detail", "instance", "code", "traceId"));
	}

	static Example exampleOf(ErrorCode code) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("type", code.type().toString());
		body.put("title", code.title());
		body.put("status", code.status().value());
		body.put("detail", detailOf(code));
		body.put("instance", "/api/v1/...");
		body.put("code", code.name());
		body.put("traceId", "a1b2c3d4");
		if (code == ErrorCode.VALIDATION_FAILED) {
			body.put("errors", List.of(Map.of("field", "amountKobo", "message", "must not be null")));
		}
		return new Example().summary(code.title()).value(body);
	}

	/** A switch over every constant, so a new code does not compile until it has an example. */
	private static String detailOf(ErrorCode code) {
		return switch (code) {
			case VALIDATION_FAILED -> "Request validation failed.";
			case UNAUTHENTICATED -> "Authentication is required to access this resource.";
			case FORBIDDEN -> "You do not have permission to perform this action.";
			case NOT_FOUND -> "Meter 6f1c2a34-5b6d-4e7f-8a9b-0c1d2e3f4a5b was not found.";
			case METHOD_NOT_ALLOWED -> "Method 'DELETE' is not supported.";
			case NOT_ACCEPTABLE -> "Acceptable representations: [application/json].";
			case UNSUPPORTED_MEDIA_TYPE -> "Content-Type 'text/plain' is not supported.";
			case ILLEGAL_STATE_TRANSITION -> "Only a suspended meter can be resumed. This one is ACTIVE.";
			case CONCURRENT_MODIFICATION -> "The resource was modified by another request. Retry with fresh data.";
			case DUPLICATE_ACCOUNT -> "An account with this email already exists.";
			case DUPLICATE_RESOURCE -> "A meter with this serial number is already registered.";
			case UNIT_OCCUPIED -> "This unit already has an active tenancy.";
			case INVALID_INVITE_CODE -> "This invite code is invalid or has expired. Ask your landlord for a new one.";
			case INVALID_CURRENT_PASSWORD -> "The current password is not correct.";
			case IDEMPOTENCY_KEY_REUSED -> "This idempotency key was already used for a different request.";
			case INSUFFICIENT_WALLET_BALANCE -> "Wallet balance is ₦1,200.00 but the purchase requires ₦2,000.00.";
			case METER_NOT_OPERATIONAL -> "This meter is suspended and cannot be credited.";
			case RATE_LIMITED -> "Too many requests. Try again in 12 seconds.";
			case PAYMENT_GATEWAY_ERROR -> "The payment provider is not available right now. Try again shortly.";
			case TEMPORARILY_UNAVAILABLE -> "Prices cannot be changed right now. Nothing was saved. Try again shortly.";
			case INTERNAL_ERROR -> "An unexpected error occurred. Quote the traceId if you contact support.";
		};
	}

}
