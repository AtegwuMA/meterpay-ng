package com.theodomart.energy.meter.domain;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.error.IllegalStateTransitionException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Entity
@Table(name = "meters")
public class Meter {

	private static final Pattern SERIAL = Pattern.compile("[A-Z0-9-]{4,40}");

	@Id
	private UUID id;

	@Column(name = "landlord_id", nullable = false, updatable = false)
	private UUID landlordId;

	@Column(name = "unit_id")
	private UUID unitId;

	@Column(name = "serial_number", nullable = false, updatable = false)
	private String serialNumber;

	@Enumerated(EnumType.STRING)
	@Column(name = "gateway_type", nullable = false, updatable = false)
	private GatewayType gatewayType;

	@Column(name = "external_device_id", updatable = false)
	private String externalDeviceId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private MeterStatus status;

	@Enumerated(EnumType.STRING)
	@Column(name = "status_before_suspension")
	private MeterStatus statusBeforeSuspension;

	@Column(name = "last_register_wh", nullable = false)
	private long lastRegisterWh;

	@Column(name = "last_reading_at")
	private Instant lastReadingAt;

	/** The relay state reported with the newest reading, null before the first (M7-02). */
	@Column(name = "last_relay_closed")
	private Boolean lastRelayClosed;

	@Column(name = "credit_balance_wh", nullable = false)
	private long creditBalanceWh;

	@Column(name = "low_credit_threshold_wh", nullable = false)
	private long lowCreditThresholdWh;

	/** When it went on its unit (M7-07). */
	@Column(name = "assigned_at")
	private Instant assignedAt;

	/** When it was replaced (M7-07). Set exactly when the status is DECOMMISSIONED. */
	@Column(name = "decommissioned_at")
	private Instant decommissionedAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	private Long version;

	protected Meter() {
		// for JPA
	}

	private Meter(UUID landlordId, String serialNumber, GatewayType gatewayType, String externalDeviceId,
			long lowCreditThresholdWh, Instant now) {
		this.id = UUID.randomUUID();
		this.landlordId = Objects.requireNonNull(landlordId, "landlordId");
		this.serialNumber = normaliseSerial(serialNumber);
		this.gatewayType = Objects.requireNonNull(gatewayType, "gatewayType");
		this.externalDeviceId = externalDeviceId == null || externalDeviceId.isBlank() ? null : externalDeviceId.strip();
		if (gatewayType == GatewayType.TUYA && this.externalDeviceId == null) {
			throw new IllegalArgumentException("A Tuya meter needs an external device id");
		}
		if (lowCreditThresholdWh < 0) {
			throw new IllegalArgumentException("Low credit threshold cannot be negative");
		}
		this.lowCreditThresholdWh = lowCreditThresholdWh;
		this.status = MeterStatus.PROVISIONED;
		this.createdAt = Objects.requireNonNull(now, "now");
		this.updatedAt = now;
	}

	public static Meter register(UUID landlordId, String serialNumber, GatewayType gatewayType,
			String externalDeviceId, long lowCreditThresholdWh, Instant now) {
		return new Meter(landlordId, serialNumber, gatewayType, externalDeviceId, lowCreditThresholdWh, now);
	}

	/** Serials are printed on hardware and retyped by hand, so case must not make two entries for one device. */
	private static String normaliseSerial(String serialNumber) {
		String value = serialNumber == null ? "" : serialNumber.strip().toUpperCase(Locale.ROOT);
		if (!SERIAL.matcher(value).matches()) {
			throw new IllegalArgumentException("Serial number must be 4 to 40 letters, digits or dashes");
		}
		return value;
	}

	/**
	 * Installs the meter on a unit. Repeating it for the same unit changes nothing, so a client retry is safe.
	 *
	 * @throws IllegalStateException if it is already installed elsewhere: its credit and readings belong to that
	 * unit's tenant, so a meter never moves (DESIGN 17.1)
	 */
	public void assignToUnit(UUID unitId, Instant now) {
		Objects.requireNonNull(unitId, "unitId");
		if (unitId.equals(this.unitId)) {
			return;
		}
		if (this.unitId != null) {
			throw new IllegalStateException("Meter is already assigned to another unit");
		}
		this.unitId = unitId;
		this.assignedAt = Objects.requireNonNull(now, "now");
		this.updatedAt = now;
	}

	/**
	 * Moves the credit by a signed amount. Called only by the meter credit ledger (M5-02), which records every
	 * change, so the balance is always the sum of its entries. It may go below zero: consumption is billed as it
	 * is read, and the cutoff follows (DESIGN 7.2).
	 *
	 * @throws ArithmeticException if the balance would overflow
	 */
	public void changeCredit(Energy delta, Instant now) {
		Objects.requireNonNull(delta, "delta");
		this.creditBalanceWh = Math.addExact(creditBalanceWh, delta.wh());
		this.updatedAt = Objects.requireNonNull(now, "now");
	}

	/**
	 * Takes a new reading as the meter's baseline (DESIGN 8.3 steps 4 and 5) and returns the Wh to bill for it, the
	 * register's rise since the last reading, with the tamper rule it broke, if any (M7-02).
	 * <p>
	 * Nothing is billed for the first reading (a counter starts anywhere, so it is only a baseline), for a reading
	 * taken while the meter was PROVISIONED (no tenant's credit to draw on), or for one no newer than the last (a
	 * late reading is history, not consumption; the baseline stays). A PROVISIONED meter on a unit becomes ACTIVE with
	 * its first reading after installation (7.2).
	 * <p>
	 * A register that went back is not billed and breaks REGISTER_DECREASE. A rise on a CUTOFF meter whose previous
	 * reading already reported the relay open is billed and breaks CONSUMPTION_WHILE_CUTOFF: draw before the relay
	 * opened is expected and is not counted. Either rule moves an ACTIVE, LOW_CREDIT or CUTOFF meter to
	 * TAMPER_SUSPECTED; a meter in any other state keeps it, and the rule is only reported.
	 *
	 * @throws IllegalArgumentException if the register is negative
	 * @throws IllegalStateTransitionException if the meter is decommissioned: its readings belong to no one
	 */
	public RecordedReading recordReading(long registerWh, boolean relayClosed, Instant readAt, Instant now) {
		Objects.requireNonNull(readAt, "readAt");
		if (registerWh < 0) {
			throw new IllegalArgumentException("A register cannot be negative: " + registerWh + " Wh");
		}
		if (status == MeterStatus.DECOMMISSIONED) {
			throw new IllegalStateTransitionException("A decommissioned meter takes no readings.");
		}
		if (lastReadingAt != null && !readAt.isAfter(lastReadingAt)) {
			return RecordedReading.NOTHING;
		}
		boolean billable = lastReadingAt != null && status != MeterStatus.PROVISIONED;
		boolean relayWasReportedOpen = Boolean.FALSE.equals(lastRelayClosed);
		long deltaWh = Math.subtractExact(registerWh, lastRegisterWh);
		this.lastRegisterWh = registerWh;
		this.lastReadingAt = readAt;
		this.lastRelayClosed = relayClosed;
		this.updatedAt = Objects.requireNonNull(now, "now");
		if (status == MeterStatus.PROVISIONED && unitId != null) {
			transitionTo(MeterStatus.ACTIVE, now);
		}
		if (!billable) {
			return RecordedReading.NOTHING;
		}
		if (deltaWh < 0) {
			suspectTamper(now);
			return new RecordedReading(0, TamperRule.REGISTER_DECREASE);
		}
		if (deltaWh > 0 && status == MeterStatus.CUTOFF && relayWasReportedOpen) {
			suspectTamper(now);
			return new RecordedReading(deltaWh, TamperRule.CONSUMPTION_WHILE_CUTOFF);
		}
		return new RecordedReading(deltaWh, null);
	}

	/** Only an operational meter moves (DESIGN 7.2); a suspended or already suspected one keeps its state. */
	private void suspectTamper(Instant now) {
		if (status == MeterStatus.ACTIVE || status == MeterStatus.LOW_CREDIT || status == MeterStatus.CUTOFF) {
			transitionTo(MeterStatus.TAMPER_SUSPECTED, now);
		}
	}

	/**
	 * Clears a tamper suspicion (DESIGN 7.2, M7-02). The meter goes to the state its credit calls for now, since
	 * readings and purchases went on while it was suspected: CUTOFF with no credit, LOW_CREDIT at or below its
	 * threshold, ACTIVE above it. No relay command is needed: the supply already followed the credit.
	 *
	 * @throws IllegalStateTransitionException if the meter is not TAMPER_SUSPECTED
	 */
	public void clearTamper(Instant now) {
		if (status != MeterStatus.TAMPER_SUSPECTED) {
			throw new IllegalStateTransitionException(
					"Only a meter suspected of tampering can be cleared. This one is " + status + ".");
		}
		if (creditBalanceWh <= 0) {
			transitionTo(MeterStatus.CUTOFF, now);
		}
		else if (creditBalanceWh <= lowCreditThresholdWh) {
			transitionTo(MeterStatus.LOW_CREDIT, now);
		}
		else {
			transitionTo(MeterStatus.ACTIVE, now);
		}
	}

	/**
	 * An ACTIVE or LOW_CREDIT meter with no credit left moves to CUTOFF (DESIGN 7.2). Other states are left alone: a
	 * suspended meter keeps its state, and {@link #supplyAllowed()} says whether its power should be cut (17.9).
	 *
	 * @return true if the meter has just been cut off
	 */
	public boolean cutOffIfDue(Instant now) {
		if ((status == MeterStatus.ACTIVE || status == MeterStatus.LOW_CREDIT) && creditBalanceWh <= 0) {
			transitionTo(MeterStatus.CUTOFF, now);
			return true;
		}
		return false;
	}

	/**
	 * Whether the relay should be closed (DESIGN 7.2, 17.9). Not for a CUTOFF or DECOMMISSIONED meter. A suspension
	 * leaves the power as it was, but the zero-credit cutoff still applies: a meter suspended while cut off, or
	 * suspended with credit that has run out since, has no supply either. A meter suspected of tampering is supplied
	 * while it has credit, like an active one (M7-02).
	 */
	public boolean supplyAllowed() {
		return switch (status) {
			case CUTOFF, DECOMMISSIONED -> false;
			case TAMPER_SUSPECTED -> creditBalanceWh > 0;
			case SUSPENDED -> statusBeforeSuspension != MeterStatus.CUTOFF && !(creditBalanceWh <= 0
					&& (statusBeforeSuspension == MeterStatus.ACTIVE || statusBeforeSuspension == MeterStatus.LOW_CREDIT
							|| statusBeforeSuspension == MeterStatus.TAMPER_SUSPECTED));
			default -> true;
		};
	}

	/**
	 * An ACTIVE meter whose credit is at or below its threshold moves to LOW_CREDIT (DESIGN 7.2). Any other state is
	 * left alone: a suspended meter keeps its state until resumed, and the move back to ACTIVE is a purchase's.
	 *
	 * @return true if the meter has just entered LOW_CREDIT
	 */
	public boolean enterLowCreditIfDue(Instant now) {
		if (status == MeterStatus.ACTIVE && creditBalanceWh <= lowCreditThresholdWh) {
			transitionTo(MeterStatus.LOW_CREDIT, now);
			return true;
		}
		return false;
	}

	/**
	 * Called once purchased credit is on the meter (DESIGN 7.2). A cut-off meter always goes back to ACTIVE, even if
	 * the new credit is still below the threshold; a LOW_CREDIT meter goes back only once it is above it. Any other
	 * state is left alone: whether a purchase may happen at all is the caller's rule. A meter suspected of tampering
	 * keeps its state, but if this purchase brought its credit back above zero its supply was cut and is restored.
	 *
	 * @param credited the energy the purchase put on the meter, already in its credit
	 * @return true if the meter was cut off, so its relay must be closed again
	 */
	public boolean restoreAfterPurchase(Energy credited, Instant now) {
		if (status == MeterStatus.TAMPER_SUSPECTED) {
			return creditBalanceWh > 0 && creditBalanceWh - credited.wh() <= 0;
		}
		if (status == MeterStatus.CUTOFF) {
			transitionTo(MeterStatus.ACTIVE, now);
			return true;
		}
		if (status == MeterStatus.LOW_CREDIT && creditBalanceWh > lowCreditThresholdWh) {
			transitionTo(MeterStatus.ACTIVE, now);
		}
		return false;
	}

	/**
	 * The only way the status changes. The saved state is kept here rather than in suspend and resume, so no
	 * caller can enter or leave SUSPENDED without it staying correct.
	 *
	 * @throws IllegalStateTransitionException if {@link MeterStatus} does not allow the move
	 */
	public void transitionTo(MeterStatus target, Instant now) {
		if (!leavesSuspensionCorrectly(target)) {
			throw new IllegalStateTransitionException("meter", status, target);
		}
		move(target, now);
	}

	private void move(MeterStatus target, Instant now) {
		if (!status.canTransitionTo(target)) {
			throw new IllegalStateTransitionException("meter", status, target);
		}
		this.statusBeforeSuspension = target == MeterStatus.SUSPENDED ? status : null;
		this.status = target;
		this.updatedAt = Objects.requireNonNull(now, "now");
		if (target == MeterStatus.DECOMMISSIONED) {
			this.decommissionedAt = now;
		}
	}

	/**
	 * {@link MeterStatus} allows every state a suspended meter could return to, but it cannot know which one this
	 * meter came from. Without this check a reading could move a suspended meter to ACTIVE behind the landlord's back.
	 */
	private boolean leavesSuspensionCorrectly(MeterStatus target) {
		return status != MeterStatus.SUSPENDED || target == MeterStatus.DECOMMISSIONED
				|| target == statusBeforeSuspension;
	}

	/**
	 * Takes an installed meter out of service for good, so another can take its place (DESIGN 17.1, M7-07). It keeps
	 * its unit, as the record of where it was.
	 * <p>
	 * A suspended meter must be resumed first: the new meter starts PROVISIONED, so replacing would quietly lift the
	 * suspension.
	 *
	 * @throws IllegalStateTransitionException if it is on no unit, suspended or already decommissioned
	 */
	public void decommissionForReplacement(Instant now) {
		if (unitId == null) {
			throw new IllegalStateTransitionException("This meter is not on a unit, so there is nothing to replace.");
		}
		if (status == MeterStatus.SUSPENDED) {
			throw new IllegalStateTransitionException("Resume this meter before replacing it.");
		}
		transitionTo(MeterStatus.DECOMMISSIONED, now);
	}

	/** @throws IllegalStateTransitionException if already suspended or decommissioned */
	public void suspend(Instant now) {
		transitionTo(MeterStatus.SUSPENDED, now);
	}

	/**
	 * Returns the meter to the state it was suspended from, unless its credit ran out meanwhile: a suspension leaves
	 * the power on and readings keep deducting (DESIGN 17.9), so a meter suspended as ACTIVE or LOW_CREDIT with no
	 * credit left resumes as CUTOFF. Only resume may make that move: {@link #transitionTo} still refuses anything but
	 * the saved state, so no reading can take a meter out of SUSPENDED.
	 *
	 * @throws IllegalStateTransitionException if the meter is not suspended
	 */
	public void resume(Instant now) {
		if (status != MeterStatus.SUSPENDED) {
			throw new IllegalStateTransitionException("Only a suspended meter can be resumed. This one is " + status + ".");
		}
		boolean hadCreditStates = statusBeforeSuspension == MeterStatus.ACTIVE
				|| statusBeforeSuspension == MeterStatus.LOW_CREDIT;
		move(hadCreditStates && creditBalanceWh <= 0 ? MeterStatus.CUTOFF : statusBeforeSuspension, now);
	}

	public UUID getId() {
		return id;
	}

	public UUID getLandlordId() {
		return landlordId;
	}

	public UUID getUnitId() {
		return unitId;
	}

	public String getSerialNumber() {
		return serialNumber;
	}

	public GatewayType getGatewayType() {
		return gatewayType;
	}

	public String getExternalDeviceId() {
		return externalDeviceId;
	}

	public MeterStatus getStatus() {
		return status;
	}

	public MeterStatus getStatusBeforeSuspension() {
		return statusBeforeSuspension;
	}

	public long getLastRegisterWh() {
		return lastRegisterWh;
	}

	public Instant getLastReadingAt() {
		return lastReadingAt;
	}

	public Boolean getLastRelayClosed() {
		return lastRelayClosed;
	}

	public long getCreditBalanceWh() {
		return creditBalanceWh;
	}

	public long getLowCreditThresholdWh() {
		return lowCreditThresholdWh;
	}

	public Instant getAssignedAt() {
		return assignedAt;
	}

	public Instant getDecommissionedAt() {
		return decommissionedAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		return o instanceof Meter other && Objects.equals(id, other.getId());
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(id);
	}

	@Override
	public String toString() {
		return "Meter[id=" + id + ", status=" + status + "]";
	}

}
