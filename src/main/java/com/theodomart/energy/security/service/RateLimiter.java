package com.theodomart.energy.security.service;

import com.theodomart.energy.common.error.RateLimitExceededException;

public interface RateLimiter {

	/**
	 * Counts one request. If the count cannot be kept because Redis is unreachable, the request is let through
	 * (DESIGN 17.17).
	 *
	 * @param subject who is limited: an IP, a user id, or several parts that together name one bucket
	 * @throws RateLimitExceededException when the limit is used up
	 */
	void check(RateLimit limit, String... subject);

}
