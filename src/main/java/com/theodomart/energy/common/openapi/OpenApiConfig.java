package com.theodomart.energy.common.openapi;

import com.theodomart.energy.common.error.ErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.time.YearMonth;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.prepost.PreAuthorize;

/** The document behind Swagger UI. What can be read from the code is, so the docs cannot drift from it. */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

	static final String BEARER = "bearerAuth";

	private static final Pattern ROLE = Pattern.compile("'(\\w+)'");

	/** ADR-0002: integers in the smallest unit, so clients must know what to divide by. By the end of the name. */
	private static final Map<String, String> UNITS = Map.of("Kobo", "In kobo: divide by 100 for naira.", "KoboPerKwh",
			"In kobo per kWh: divide by 100 for naira.", "Wh", "In watt-hours: divide by 1000 for kWh.", "BasisPoints",
			"In basis points: 100 is 1%.", "Dv", "In decivolts: divide by 10 for volts.");

	static {
		SpringDocUtils.getConfig()
			.replaceWithSchema(YearMonth.class, new StringSchema().pattern("\\d{4}-\\d{2}").example("2026-12"));
	}

	@Bean
	OpenAPI meterPayApi() {
		Components components = new Components()
			.addSecuritySchemes(BEARER,
					new SecurityScheme().type(SecurityScheme.Type.HTTP)
						.scheme("bearer")
						.bearerFormat("JWT")
						.description("The accessToken from /auth/login. It lasts 15 minutes; /auth/refresh gives a new one."))
			.addSchemas(ErrorResponses.PROBLEM, ErrorResponses.problemSchema());
		for (ErrorCode code : ErrorCode.values()) {
			components.addExamples(code.name(), ErrorResponses.exampleOf(code));
		}
		return new OpenAPI().info(new Info().title("MeterPay API").version("v1").description("""
				Prepaid electricity sub-metering for multi-unit buildings.

				- **Money and energy are integers**: kobo and watt-hours, never decimals. Field names end in their unit.
				- **Errors** are `application/problem+json`. Branch on `code`.
				- **Retries**: endpoints that move money need an `Idempotency-Key`. The same key and request again \
				returns the first result and moves nothing.
				- **Someone else's resource** is a 404, exactly like one that does not exist.
				- **Times** are UTC instants. Dates and report months are Lagos time."""))
			.components(components)
			.tags(ApiTags.ALL)
			.addSecurityItem(new SecurityRequirement().addList(BEARER));
	}

	@Bean
	OperationCustomizer errorResponses() {
		return new ErrorResponses();
	}

	/** Says who may call an endpoint, from the rule that decides it. */
	@Bean
	OperationCustomizer callers() {
		return (operation, method) -> {
			PreAuthorize rule = ErrorResponses.find(method, PreAuthorize.class);
			String who = rule != null ? "Role: " + rolesIn(rule.value()) + "."
					: ErrorResponses.isPublic(method) ? "No token needed." : "Any signed-in user.";
			String description = operation.getDescription();
			return operation
				.description(description == null || description.isBlank() ? who : description + "\n\n" + who);
		};
	}

	@Bean
	OpenApiCustomizer units() {
		return api -> {
			api.getComponents().getSchemas().values().forEach(OpenApiConfig::describeUnits);
			api.getPaths()
				.values()
				.stream()
				.flatMap(path -> path.readOperations().stream())
				.filter(operation -> operation.getParameters() != null)
				.flatMap(operation -> operation.getParameters().stream())
				.forEach(OpenApiConfig::describeUnit);
		};
	}

	private static String rolesIn(String rule) {
		return ROLE.matcher(rule).results().map(role -> role.group(1)).collect(Collectors.joining(" or "));
	}

	private static void describeUnits(Schema<?> schema) {
		if (schema.getProperties() != null) {
			schema.getProperties().forEach((name, property) -> {
				String unit = unitOf(name);
				if (unit != null) {
					property.setDescription(join(property.getDescription(), unit));
				}
			});
		}
	}

	private static void describeUnit(Parameter parameter) {
		String unit = unitOf(parameter.getName());
		if (unit != null) {
			parameter.setDescription(join(parameter.getDescription(), unit));
		}
	}

	static String unitOf(String name) {
		return UNITS.entrySet()
			.stream()
			.filter(unit -> name.endsWith(unit.getKey()))
			.map(Map.Entry::getValue)
			.findFirst()
			.orElse(null);
	}

	private static String join(String description, String unit) {
		return description == null ? unit : description + " " + unit;
	}

}
