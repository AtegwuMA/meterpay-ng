package com.theodomart.energy.security.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theodomart.energy.security.service.RateLimit;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;

class RateLimitPropertiesTest {

	@Test
	void productionHasTheLimitsOfTheDesign() throws Exception {
		MutablePropertySources sources = new MutablePropertySources();
		new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
			.forEach(sources::addLast);

		RateLimitProperties limits = new Binder(ConfigurationPropertySources.from(sources))
			.bind("meterpay.security.rate-limits", RateLimitProperties.class)
			.get();

		assertThat(limits.perMinute()).isEqualTo(Map.of(RateLimit.GLOBAL, 300, RateLimit.LOGIN, 5, RateLimit.REGISTER,
				10, RateLimit.REFRESH, 30, RateLimit.PASSWORD, 5, RateLimit.MONEY, 20));
	}

	@Test
	void aMissingOrZeroLimitStopsTheApp() {
		Map<RateLimit, Integer> limits = new EnumMap<>(RateLimit.class);
		for (RateLimit limit : RateLimit.values()) {
			limits.put(limit, 1);
		}
		limits.put(RateLimit.LOGIN, 0);
		assertThatThrownBy(() -> new RateLimitProperties(limits)).hasMessageContaining("per-minute.login");

		limits.remove(RateLimit.LOGIN);
		assertThatThrownBy(() -> new RateLimitProperties(limits)).hasMessageContaining("per-minute.login");
		assertThatThrownBy(() -> new RateLimitProperties(null)).hasMessageContaining("per-minute.global");
	}

}
