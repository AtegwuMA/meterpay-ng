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

	@Column(name = "credit_balance_wh", nullable = false)
	private long creditBalanceWh;

	@Column(name = "low_credit_threshold_wh", nullable = false)
	private long lowCreditThresholdWh;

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
	 * unit's tenant, so moving a meter needs its own decommissioning flow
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
		this.updatedAt = Objects.requireNonNull(now, "now");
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
	 * Takes a new reading as the meter's baseline (DESIGN 8.3 steps 4 and 5) and returns the Wh to bill for it: the
	 * register's rise since the last reading, or a negative number if the register went back.
	 * <p>
	 * Nothing is billed for the first reading (a counter starts anywhere, so it is only a baseline), for a reading
	 * taken while the meter was PROVISIONED (no tenant's credit to draw on), or for one no newer than the last (a
	 * late reading is history, not consumption; the baseline stays). A PROVISIONED meter on a unit becomes ACTIVE with
	 * its first reading after installation (7.2).
	 *
	 * @throws IllegalArgumentException if the register is negative
	 * @throws IllegalStateTransitionException if the meter is decommissioned: its readings belong to no one
	 */
	public long recordReading(long registerWh, Instant readAt, Instant now) {
		Objects.requireNonNull(readAt, "readAt");
		if (registerWh < 0) {
			throw new IllegalArgumentException("A register cannot be negative: " + registerWh + " Wh");
		}
		if (status == MeterStatus.DECOMMISSIONED) {
			throw new IllegalStateTransitionException("A decommissioned meter takes no readings.");
		}
		if (lastReadingAt != null && !readAt.isAfter(lastReadingAt)) {
			return 0;
		}
		boolean billable = lastReadingAt != null && status != MeterStatus.PROVISIONED;
		long deltaWh = Math.subtractExact(registerWh, lastRegisterWh);
		this.lastRegisterWh = registerWh;
		this.lastReadingAt = readAt;
		this.updatedAt = Objects.requireNonNull(now, "now");
		if (status == MeterStatus.PROVISIONED && unitId != null) {
			transitionTo(MeterStatus.ACTIVE, now);
		}
		return billable ? deltaWh : 0;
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
	 * suspended with credit that has run out since, has no supply either.
	 */
	public boolean supplyAllowed() {
		return switch (status) {
			case CUTOFF, DECOMMISSIONED -> false;
			case SUSPENDED -> statusBeforeSuspension != MeterStatus.CUTOFF && !(creditBalanceWh <= 0
					&& (statusBeforeSuspension == MeterStatus.ACTIVE || statusBeforeSuspension == MeterStatus.LOW_CREDIT));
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
	 * state is left alone: whether a purchase may happen at all is the caller's rule.
	 *
	 * @return true if the meter was cut off, so its relay must be closed again
	 */
	public boolean restoreAfterPurchase(Instant now) {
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
	}

	/**
	 * {@link MeterStatus} allows every state a suspended meter could return to, but it cannot know which one this
	 * meter came from. Without this check a reading could move a suspended meter to ACTIVE behind the landlord's back.
	 */
	private boolean leavesSuspensionCorrectly(MeterStatus target) {
		return status != MeterStatus.SUSPENDED || target == MeterStatus.DECOMMISSIONED
				|| target == statusBeforeSuspension;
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

	public long getCreditBalanceWh() {
		return creditBalanceWh;
	}

	public long getLowCreditThresholdWh() {
		return lowCreditThresholdWh;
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
