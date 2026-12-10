package com.theodomart.energy.security.config;

import com.theodomart.energy.common.error.RateLimitExceededException;
import com.theodomart.energy.common.web.ClientIp;
import com.theodomart.energy.security.service.RateLimit;
import com.theodomart.energy.security.service.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** The limit on everything one IP sends (DESIGN 11). The narrower limits are checked by the endpoints they guard. */
final class GlobalRateLimitFilter extends OncePerRequestFilter {

	private final RateLimiter limiter;

	private final HandlerExceptionResolver resolver;

	GlobalRateLimitFilter(RateLimiter limiter, HandlerExceptionResolver resolver) {
		this.limiter = limiter;
		this.resolver = resolver;
	}

	/** A health probe must never be told the app is busy, whoever else shares its address. */
	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return request.getRequestURI().startsWith("/actuator/health");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		try {
			limiter.check(RateLimit.GLOBAL, ClientIp.of(request));
		}
		catch (RateLimitExceededException ex) {
			// Outside Spring MVC, so the advice has to be asked for, as for 401 and 403.
			resolver.resolveException(request, response, null, ex);
			return;
		}
		chain.doFilter(request, response);
	}

}
