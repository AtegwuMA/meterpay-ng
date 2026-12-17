package com.theodomart.energy.security.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CorsPropertiesTest {

	@Test
	void noOriginIsAllowedUnlessConfigured() {
		assertThat(new CorsProperties(null).allowedOrigins()).isEmpty();
		assertThat(new CorsProperties(List.of()).allowedOrigins()).isEmpty();
	}

	@Test
	void acceptsOriginsAsABrowserSendsThem() {
		List<String> origins = List.of("https://app.example.com", "http://localhost:5173", "http://127.0.0.1:3000");

		assertThat(new CorsProperties(origins).allowedOrigins()).isEqualTo(origins);
	}

	@ParameterizedTest
	@ValueSource(strings = { "*", "https://*.example.com", "null", "", "app.example.com", "https://app.example.com/",
			"https://app.example.com/login", "https://App.example.com", "ftp://example.com", "https://",
			"https://app.example.com https://other.example.com" })
	void refusesAnythingThatWouldNeverMatchOrWouldMatchTooMuch(String origin) {
		assertThatIllegalStateException().isThrownBy(() -> new CorsProperties(List.of(origin)))
			.withMessageContaining("CORS_ALLOWED_ORIGINS");
	}

}
