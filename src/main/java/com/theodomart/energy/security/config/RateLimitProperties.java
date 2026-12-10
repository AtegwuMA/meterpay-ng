package com.theodomart.energy.security.config;

import com.theodomart.energy.security.service.RateLimit;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("meterpay.security.rate-limits")
public record RateLimitProperties(Map<RateLimit, Integer> perMinute) {

	public RateLimitProperties {
		// A limit missing from the configuration must stop the app, not quietly stop limiting.
		for (RateLimit limit : RateLimit.values()) {
			Integer value = perMinute == null ? null : perMinute.get(limit);
			if (value == null || value < 1) {
				throw new IllegalStateException("meterpay.security.rate-limits.per-minute." + limit.name().toLowerCase(Locale.ROOT)
						+ " must be at least 1");
			}
		}
		perMinute = Map.copyOf(perMinute);
	}

	public int perMinute(RateLimit limit) {
		return perMinute.get(limit);
	}

}
