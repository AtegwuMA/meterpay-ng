package com.theodomart.energy.vending.service;

/**
 * What a settlement did.
 *
 * @param refundKobo returned to the tenant's wallet, VAT and fee shares included
 * @param refundedWh the credit the refund paid back; credit beyond the tenant's purchases (an adjustment) is not money
 * and is removed without a refund
 */
public record CreditSettlementView(long refundKobo, long refundedWh) {

}
