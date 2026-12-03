package com.theodomart.energy.vending.domain;

/**
 * Where a purchase's credit is. The money and the cloud balance are settled when the purchase is made; what is left
 * is telling the meter itself (DESIGN 8.2 step 5, M5-05).
 */
public enum PurchaseStatus {

	COMPLETED, CREDIT_PUSH_PENDING, CREDIT_PUSHED

}
