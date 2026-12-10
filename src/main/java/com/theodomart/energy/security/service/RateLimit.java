package com.theodomart.energy.security.service;

/** The limits of DESIGN 11. How many requests a minute each allows is configuration. */
public enum RateLimit {

	/** Every request, per IP. */
	GLOBAL,

	/** Per IP and email. */
	LOGIN,

	/** Per IP. Slows the guessing of invite codes and mass registration. */
	REGISTER,

	/** Per IP. */
	REFRESH,

	/** Changing a password, per user. Slows guessing the current one with a stolen access token. */
	PASSWORD,

	/** Starting a top-up and buying energy, together, per user. */
	MONEY

}
