package com.theodomart.energy.vending.service;

import com.theodomart.energy.common.error.DomainException;
import com.theodomart.energy.common.error.ErrorCode;

/** The meter exists and the caller may use it, but it cannot take credit now. Maps to 422. */
public class MeterNotOperationalException extends DomainException {

	public MeterNotOperationalException(String detail) {
		super(ErrorCode.METER_NOT_OPERATIONAL, detail);
	}

}
