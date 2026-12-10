package com.theodomart.energy.security.config;

import com.theodomart.energy.security.service.RateLimiter;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerExceptionResolver;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
class RateLimitConfig {

	/** After the correlation id, so a refusal has a traceId; before Spring Security, so bad tokens count too. */
	@Bean
	FilterRegistrationBean<GlobalRateLimitFilter> globalRateLimitFilter(RateLimiter limiter,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
		var registration = new FilterRegistrationBean<>(new GlobalRateLimitFilter(limiter, resolver));
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
		return registration;
	}

	/** While Redis is away its commands fail at once. By default they would queue up until they time out. */
	@Bean
	LettuceClientOptionsBuilderCustomizer rejectCommandsWhileDisconnected() {
		return options -> options.disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS);
	}

}
