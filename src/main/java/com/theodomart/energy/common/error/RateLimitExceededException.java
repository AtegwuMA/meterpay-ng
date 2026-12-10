package com.theodomart.energy.common.error;

/** Too many requests for one of the limits in DESIGN 11. Becomes a 429 with {@code Retry-After}. */
public final class RateLimitExceededException extends DomainException {

	private final long retryAfterSeconds;

	/** @param retryAfterSeconds when the next request will be let through, at least 1 */
	public RateLimitExceededException(long retryAfterSeconds) {
		super(ErrorCode.RATE_LIMITED, "Too many requests. Try again in " + retryAfterSeconds
				+ (retryAfterSeconds == 1 ? " second." : " seconds."));
		this.retryAfterSeconds = retryAfterSeconds;
	}

	public long retryAfterSeconds() {
		return retryAfterSeconds;
	}

}
