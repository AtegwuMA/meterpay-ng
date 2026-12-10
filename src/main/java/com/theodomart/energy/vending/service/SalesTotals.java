package com.theodomart.energy.vending.service;

/** A meter's purchases over a period, added up. {@code netKobo} is the landlord's share. */
public record SalesTotals(long purchases, long grossKobo, long vatKobo, long feeKobo, long netKobo, long energyWh) {

}
