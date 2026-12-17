package com.theodomart.energy.security.config;

import com.theodomart.energy.common.web.CorrelationIdFilter;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CorsProperties.class)
class CorsConfig {

	/**
	 * Before the rate limit and Spring Security, so a 429 or a 401 carries the headers too. Without them the browser
	 * hides the answer, and a web app could not tell an expired session from a broken network. After the correlation
	 * id, so every answer has one.
	 */
	@Bean
	FilterRegistrationBean<CorsFilter> corsFilter(CorsProperties properties) {
		var cors = new CorsConfiguration();
		cors.setAllowedOrigins(properties.allowedOrigins());
		cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH"));
		cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, "Idempotency-Key",
				CorrelationIdFilter.HEADER));
		cors.setExposedHeaders(List.of(HttpHeaders.LOCATION, HttpHeaders.RETRY_AFTER, CorrelationIdFilter.HEADER));
		// Tokens travel in a header the app sets itself, never in a cookie the browser would add.
		cors.setAllowCredentials(false);
		cors.setMaxAge(Duration.ofHours(1));
		// Not a bean of its own: Spring Security would find it and answer CORS a second time.
		var source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/api/**", cors);
		var registration = new FilterRegistrationBean<>(new CorsFilter(source));
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
		return registration;
	}

}
