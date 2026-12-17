package com.theodomart.energy.security.config;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The websites whose scripts may call the API (DESIGN 11). None by default, so nothing is open by accident. */
@ConfigurationProperties("meterpay.security.cors")
public record CorsProperties(List<String> allowedOrigins) {

	/** As a browser sends it: scheme, host and port, in lower case, with nothing after. */
	private static final Pattern ORIGIN = Pattern.compile("https?://[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:[0-9]{1,5})?");

	public CorsProperties {
		allowedOrigins = allowedOrigins == null ? List.of() : List.copyOf(allowedOrigins);
		for (String origin : allowedOrigins) {
			// Compared letter by letter with what the browser sends, so a wrong one would only ever fail in a browser.
			if (!ORIGIN.matcher(origin).matches()) {
				throw new IllegalStateException("meterpay.security.cors.allowed-origins (CORS_ALLOWED_ORIGINS) has \""
						+ origin + "\". Use origins such as https://app.example.com: lower case, no path, no "
						+ "trailing slash, no wildcard");
			}
		}
	}

}
