package com.theodomart.energy.vending.service;

/** Why a meter's credit changed (DESIGN 6.2). The sign each allows is checked here and in the database. */
public enum CreditEntryType {

	/** Energy bought: always adds. */
	PURCHASE,

	/** Energy used, from a reading: always takes away. */
	CONSUMPTION,

	/** A correction or a transfer between meters: either way, never zero. */
	ADJUSTMENT;

	public boolean allows(long deltaWh) {
		return switch (this) {
			case PURCHASE -> deltaWh > 0;
			case CONSUMPTION -> deltaWh < 0;
			case ADJUSTMENT -> deltaWh != 0;
		};
	}

}
