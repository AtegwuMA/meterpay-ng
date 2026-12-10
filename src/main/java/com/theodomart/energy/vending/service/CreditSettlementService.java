package com.theodomart.energy.vending.service;

public interface CreditSettlementService {

	/**
	 * Brings the meter's credit to 0 and refunds the unused part to the tenant's wallet (DESIGN 17.10), in the caller's
	 * transaction. The refund works through the tenant's purchases newest first, on this meter and
	 * any it replaced (17.1), returning each one's
	 * net, VAT and fee shares in proportion to the energy left of it, rounded down. It is one REFUND journal entry with
	 * the key {@code tenancy-end:{tenancyId}}, so a repeat posts nothing new. A negative credit is energy the tenant
	 * used and did not pay for: it is written off with an adjustment, and logged.
	 *
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	CreditSettlementView settle(CreditSettlementCommand command);

}
