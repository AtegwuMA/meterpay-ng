package com.theodomart.energy.meter.service;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.security.service.CurrentUser;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface MeterService {

	/**
	 * @throws com.theodomart.energy.common.error.DuplicateResourceException if a meter in use already has the serial
	 * number or the device
	 */
	MeterView register(UUID landlordId, RegisterMeterCommand command);

	/**
	 * Installs the landlord's meter on the landlord's unit. Someone else's meter or unit is a 404.
	 *
	 * @throws com.theodomart.energy.common.error.DuplicateResourceException if the unit already has a meter or
	 * the meter is already on another unit
	 */
	MeterView assignToUnit(UUID landlordId, UUID meterId, UUID unitId);

	/** Readable by the owning landlord and the unit's current tenant. Anyone else gets a 404. */
	MeterView get(CurrentUser user, UUID meterId);

	/**
	 * Someone else's meter is a 404.
	 *
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if it is already suspended or is
	 * decommissioned
	 */
	MeterView suspend(UUID landlordId, UUID meterId);

	/**
	 * Returns the meter to the state it was suspended from. Someone else's meter is a 404.
	 *
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if it is not suspended
	 */
	MeterView resume(UUID landlordId, UUID meterId);

	/**
	 * Clears a tamper suspicion: the meter goes to the state its credit calls for (M7-02). Someone else's meter is a
	 * 404.
	 *
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if it is not TAMPER_SUSPECTED
	 */
	MeterView clearTamper(UUID landlordId, UUID meterId);

	/**
	 * Decommissions the landlord's meter and puts a new one on its unit (DESIGN 17.1, M7-07). For the replacement in
	 * telemetry only, which moves the credit in the same transaction and records the audit entry. The old meter's row
	 * stays locked until then. Someone else's meter is a 404.
	 *
	 * @param command the new device. A null threshold keeps the old meter's
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if the meter is on no unit, suspended
	 * or already decommissioned
	 * @throws com.theodomart.energy.common.error.DuplicateResourceException as for {@link #register}
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	MeterReplacement replace(UUID landlordId, UUID meterId, RegisterMeterCommand command);

	// The next two are for the meter credit ledger (vending, M5-02) only, which keeps the record of every change.
	// Both join the caller's transaction and refuse to run without one, so the balance read and the change it
	// leads to are checked against one version of the meter.

	/**
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	Energy creditBalance(UUID meterId);

	/**
	 * Adds a signed amount to the meter's credit and returns the new balance. Flushed at once, so a concurrent
	 * change to the meter fails here rather than at commit.
	 *
	 * @throws org.springframework.dao.OptimisticLockingFailureException if the meter changed since this
	 * transaction read it
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	Energy changeCredit(UUID meterId, Energy delta);

	// The next two are for purchases (vending, M5-03) only. Both join the caller's transaction and refuse to run
	// without one.

	/**
	 * Locks the meter row until the caller's transaction ends and returns it as it is now. Purchases of one meter
	 * then wait their turn instead of failing each other's version check. No access check: the caller decides who may
	 * buy, and must answer a stranger exactly as for a meter that does not exist.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	MeterView lockForPurchase(UUID meterId);

	/**
	 * Moves the meter out of CUTOFF, or out of LOW_CREDIT once its credit is above the threshold (DESIGN 7.2). Call it
	 * after the purchased credit is on the meter.
	 *
	 * @param credited the energy the purchase put on the meter
	 * @return true if the meter was cut off, so its relay must be closed again (M5-05)
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	boolean restoreAfterPurchase(UUID meterId, Energy credited);

	// The next two are for readings (telemetry, M6-04) only. Both join the caller's transaction and refuse to run
	// without one, so the baseline, the deduction and the state they lead to commit together.

	/**
	 * Takes the reading as the meter's new baseline and returns the consumption to deduct for it: zero for a first
	 * reading, a reading older than the last, a meter not yet in service or decommissioned, or a register that went
	 * back (DESIGN 8.3 steps 4 and 5). A PROVISIONED meter on a unit becomes ACTIVE. A reading that breaks a tamper
	 * rule writes {@code MeterTamperDetected} and moves an operational meter to TAMPER_SUSPECTED (M7-02).
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	Energy recordReading(UUID meterId, long registerWh, boolean relayClosed, Instant readAt);

	/**
	 * Applies the credit rules after a reading's credit change (DESIGN 7.2, 8.3 step 6), writing the event to the
	 * outbox: an ACTIVE or LOW_CREDIT meter with no credit left moves to CUTOFF ({@code MeterCutoff}); a suspended
	 * meter whose credit has just run out keeps its state but gets {@code MeterCutoff} too (17.9); an ACTIVE meter at
	 * or below its threshold moves to LOW_CREDIT ({@code LowCredit}).
	 *
	 * @param deducted what the reading took off the credit, so a suspended meter is cut once, as its credit runs out
	 *
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	void checkCreditThresholds(UUID meterId, Energy deducted);

	/** The meter in use on the unit, if it has one. No access check: for settlement only. */
	Optional<MeterView> findOnUnit(UUID unitId);

	/**
	 * The meter and every other meter that is or was on its unit. A meter never moves, so any other one was replaced,
	 * and its credit was carried forward to the next (M7-07). No access check: for refunds only.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	List<UUID> meterHistory(UUID meterId);

	/**
	 * Every meter that is or was on one of these units, with its unit. One query. No access check: for reports, which
	 * check the building first.
	 */
	Map<UUID, UUID> unitsByMeter(Collection<UUID> unitIds);

	/**
	 * Locks the meter row until the caller's transaction ends and returns it as it is now, so a settlement and a
	 * reading or purchase of the same meter take turns (M6-08). No access check.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	MeterView lockForSettlement(UUID meterId);

	/**
	 * How to reach the meter's device, for commands sent outside any request (M5-05).
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	MeterDeviceView device(UUID meterId);

	/**
	 * The landlord who registered the meter, which never changes. No access check: for alerts raised outside any
	 * request (M7-01).
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	UUID landlordOf(UUID meterId);

	/** Meters in service (not PROVISIONED or DECOMMISSIONED) whose newest reading is older than this (M7-02). */
	List<SilentMeterView> silentSince(Instant before);

	/**
	 * Every meter of this gateway type that is on a unit and not decommissioned, for the reading simulator (M6-02).
	 *
	 * @param gatewayType a {@code GatewayType} name, such as {@code SIMULATED}
	 * @throws IllegalArgumentException if there is no such gateway type
	 */
	List<InstalledMeterView> installedMeters(String gatewayType);

	/** The tenant's current tenancies, newest first, each with the unit's meter if it has one. */
	List<TenantTenancyView> listTenancies(UUID tenantId);

}
