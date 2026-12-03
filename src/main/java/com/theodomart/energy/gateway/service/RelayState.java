package com.theodomart.energy.gateway.service;

/** The meter's supply switch. OPEN breaks the circuit, so the flat has no power; CLOSED is the normal state. */
public enum RelayState {

	OPEN, CLOSED

}
