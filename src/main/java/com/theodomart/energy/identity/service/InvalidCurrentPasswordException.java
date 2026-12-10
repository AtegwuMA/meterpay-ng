package com.theodomart.energy.identity.service;

import com.theodomart.energy.common.error.DomainException;
import com.theodomart.energy.common.error.ErrorCode;

/** 422 and not 401, because clients treat 401 as an expired session and would sign the user out. */
public class InvalidCurrentPasswordException extends DomainException {

	public InvalidCurrentPasswordException() {
		super(ErrorCode.INVALID_CURRENT_PASSWORD, "The current password is not correct.");
	}

}
