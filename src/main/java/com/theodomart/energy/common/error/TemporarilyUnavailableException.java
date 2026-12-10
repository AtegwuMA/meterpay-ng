package com.theodomart.energy.common.error;

/** Something this request cannot do without is down. Nothing was changed, so the client may simply try again. */
public final class TemporarilyUnavailableException extends DomainException {

	public TemporarilyUnavailableException(String detail, Throwable cause) {
		super(ErrorCode.TEMPORARILY_UNAVAILABLE, detail);
		initCause(cause);
	}

}
