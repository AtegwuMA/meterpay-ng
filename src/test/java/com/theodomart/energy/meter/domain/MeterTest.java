package com.theodomart.energy.meter.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.error.ErrorCode;
import com.theodomart.energy.common.error.IllegalStateTransitionException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class MeterTest {

	private static final Instant NOW = Instant.parse("2026-11-06T09:00:00Z");

	private final UUID landlord = UUID.randomUUID();

	private final Meter meter = Meter.register(landlord, " sim-001 ", GatewayType.SIMULATED, null, 5_000, NOW);

	@Test
	void newMeterIsProvisionedUnassignedAndEmpty() {
		assertThat(meter.getId()).isNotNull();
		assertThat(meter.getLandlordId()).isEqualTo(landlord);
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.PROVISIONED);
		assertThat(meter.getUnitId()).isNull();
		assertThat(meter.getCreditBalanceWh()).isZero();
		assertThat(meter.getLastRegisterWh()).isZero();
		assertThat(meter.getLastReadingAt()).isNull();
		assertThat(meter.getLowCreditThresholdWh()).isEqualTo(5_000);
	}

	@Test
	void serialIsTrimmedAndUpperCased() {
		assertThat(meter.getSerialNumber()).isEqualTo("SIM-001");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "abc", "has space", "under_score", "0123456789012345678901234567890123456789X" })
	void badSerialIsRejected(String serial) {
		assertThatThrownBy(() -> Meter.register(landlord, serial, GatewayType.SIMULATED, null, 0, NOW))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("Serial");
	}

	@Test
	void tuyaMeterNeedsADeviceId() {
		assertThatThrownBy(() -> Meter.register(landlord, "TUYA-1", GatewayType.TUYA, " ", 0, NOW))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("device id");
		assertThat(Meter.register(landlord, "TUYA-1", GatewayType.TUYA, " dev-1 ", 0, NOW).getExternalDeviceId())
			.isEqualTo("dev-1");
	}

	@Test
	void negativeThresholdIsRejected() {
		assertThatThrownBy(() -> Meter.register(landlord, "SIM-2", GatewayType.SIMULATED, null, -1, NOW))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void assigningIsRepeatableForTheSameUnitButNotAnotherOne() {
		UUID unit = UUID.randomUUID();

		meter.assignToUnit(unit, NOW);
		meter.assignToUnit(unit, NOW);

		assertThat(meter.getUnitId()).isEqualTo(unit);
		assertThatThrownBy(() -> meter.assignToUnit(UUID.randomUUID(), NOW)).isInstanceOf(IllegalStateException.class);
		assertThat(meter.getUnitId()).isEqualTo(unit);
	}

	@Test
	void allowedTransitionChangesStatusAndUpdatedAt() {
		Instant later = NOW.plusSeconds(60);

		meter.transitionTo(MeterStatus.ACTIVE, later);

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.ACTIVE);
		assertThat(meter.getUpdatedAt()).isEqualTo(later);
	}

	@Test
	void illegalTransitionIsRefusedAndChangesNothing() {
		assertThatThrownBy(() -> meter.transitionTo(MeterStatus.CUTOFF, NOW.plusSeconds(60)))
			.isInstanceOfSatisfying(IllegalStateTransitionException.class, ex -> {
				assertThat(ex.errorCode()).isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
				assertThat(ex).hasMessage("Cannot move meter from PROVISIONED to CUTOFF.");
			});

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.PROVISIONED);
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW);
	}

	@Test
	void decommissionedMeterCanNeverMoveAgain() {
		meter.transitionTo(MeterStatus.DECOMMISSIONED, NOW);

		for (MeterStatus target : MeterStatus.values()) {
			assertThatThrownBy(() -> meter.transitionTo(target, NOW))
				.isInstanceOf(IllegalStateTransitionException.class);
		}
	}

	@ParameterizedTest
	@EnumSource(names = { "ACTIVE", "LOW_CREDIT", "CUTOFF", "TAMPER_SUSPECTED" })
	void resumeRestoresTheStateTheMeterWasSuspendedFrom(MeterStatus previous) {
		meterIn(previous);
		meter.changeCredit(Energy.ofWh(1), NOW);

		meter.suspend(NOW.plusSeconds(60));

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.SUSPENDED);
		assertThat(meter.getStatusBeforeSuspension()).isEqualTo(previous);
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW.plusSeconds(60));

		meter.resume(NOW.plusSeconds(120));

		assertThat(meter.getStatus()).isEqualTo(previous);
		assertThat(meter.getStatusBeforeSuspension()).isNull();
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW.plusSeconds(120));
	}

	@ParameterizedTest
	@ValueSource(longs = { 0, -250 })
	void creditExhaustedWhileSuspendedResumesToCutoff(long creditWh) {
		meterIn(MeterStatus.ACTIVE);
		meter.changeCredit(Energy.ofWh(1_000), NOW);
		meter.suspend(NOW);
		meter.changeCredit(Energy.ofWh(creditWh - 1_000), NOW);

		meter.resume(NOW.plusSeconds(60));

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.CUTOFF);
		assertThat(meter.getStatusBeforeSuspension()).isNull();
	}

	@Test
	void onlyResumeMayLeaveSuspensionForCutoff() {
		meterIn(MeterStatus.LOW_CREDIT);
		meter.suspend(NOW);

		assertThatThrownBy(() -> meter.transitionTo(MeterStatus.CUTOFF, NOW))
			.isInstanceOf(IllegalStateTransitionException.class);
		meter.resume(NOW);
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.CUTOFF);
	}

	@ParameterizedTest
	@EnumSource(names = { "TAMPER_SUSPECTED", "CUTOFF" })
	void statesWithoutACreditRuleResumeAsTheyWereWhateverTheCredit(MeterStatus previous) {
		meterIn(previous);
		meter.suspend(NOW);

		meter.resume(NOW);

		assertThat(meter.getStatus()).isEqualTo(previous);
	}

	@Test
	void provisionedMeterResumesToProvisioned() {
		meter.suspend(NOW);
		meter.resume(NOW);

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.PROVISIONED);
	}

	@Test
	void suspendingTwiceKeepsTheOriginalStateToReturnTo() {
		meterIn(MeterStatus.CUTOFF);
		meter.suspend(NOW);

		assertThatThrownBy(() -> meter.suspend(NOW)).isInstanceOf(IllegalStateTransitionException.class);

		assertThat(meter.getStatusBeforeSuspension()).isEqualTo(MeterStatus.CUTOFF);
	}

	@Test
	void resumingAMeterThatIsNotSuspendedIsRefused() {
		assertThatThrownBy(() -> meter.resume(NOW.plusSeconds(60)))
			.isInstanceOfSatisfying(IllegalStateTransitionException.class, ex -> {
				assertThat(ex.errorCode()).isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
				assertThat(ex).hasMessage("Only a suspended meter can be resumed. This one is PROVISIONED.");
			});

		assertThat(meter.getUpdatedAt()).isEqualTo(NOW);
	}

	@Test
	void suspendedMeterCanOnlyReturnToItsOwnPreviousState() {
		meterIn(MeterStatus.CUTOFF);
		meter.suspend(NOW);

		assertThatThrownBy(() -> meter.transitionTo(MeterStatus.ACTIVE, NOW))
			.isInstanceOf(IllegalStateTransitionException.class)
			.hasMessage("Cannot move meter from SUSPENDED to ACTIVE.");

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.SUSPENDED);
		assertThat(meter.getStatusBeforeSuspension()).isEqualTo(MeterStatus.CUTOFF);
	}

	@Test
	void suspendedMeterCanBeDecommissionedAndForgetsThePreviousState() {
		meterIn(MeterStatus.ACTIVE);
		meter.suspend(NOW);

		meter.transitionTo(MeterStatus.DECOMMISSIONED, NOW);

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.DECOMMISSIONED);
		assertThat(meter.getStatusBeforeSuspension()).isNull();
		assertThatThrownBy(() -> meter.suspend(NOW)).isInstanceOf(IllegalStateTransitionException.class);
		assertThatThrownBy(() -> meter.resume(NOW)).isInstanceOf(IllegalStateTransitionException.class);
	}

	@Test
	void aReplacedMeterKeepsItsUnitAndRemembersWhenItCameAndWent() {
		UUID unit = UUID.randomUUID();
		meter.assignToUnit(unit, NOW);
		meter.assignToUnit(unit, NOW.plusSeconds(30));

		meter.decommissionForReplacement(NOW.plusSeconds(60));

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.DECOMMISSIONED);
		assertThat(meter.getUnitId()).isEqualTo(unit);
		assertThat(meter.getAssignedAt()).as("a repeated assignment is not a new one").isEqualTo(NOW);
		assertThat(meter.getDecommissionedAt()).isEqualTo(NOW.plusSeconds(60));
		assertThatThrownBy(() -> meter.decommissionForReplacement(NOW))
			.isInstanceOf(IllegalStateTransitionException.class);
	}

	@Test
	void aMeterOnNoUnitOrSuspendedCannotBeReplaced() {
		assertThatThrownBy(() -> meter.decommissionForReplacement(NOW))
			.isInstanceOf(IllegalStateTransitionException.class)
			.hasMessageContaining("not on a unit");

		meter.assignToUnit(UUID.randomUUID(), NOW);
		meter.suspend(NOW);

		assertThatThrownBy(() -> meter.decommissionForReplacement(NOW))
			.isInstanceOf(IllegalStateTransitionException.class)
			.hasMessageContaining("Resume");
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.SUSPENDED);
		assertThat(meter.getDecommissionedAt()).isNull();
	}

	@Test
	void assigningDoesNotActivateTheMeter() {
		meter.assignToUnit(UUID.randomUUID(), NOW);

		assertThat(meter.getStatus()).as("DESIGN 7.2 needs a first reading as well").isEqualTo(MeterStatus.PROVISIONED);
	}

	@Test
	void creditMovesBothWaysAndMayGoBelowZero() {
		meter.changeCredit(Energy.ofWh(1_000), NOW.plusSeconds(60));
		meter.changeCredit(Energy.ofWh(-1_500), NOW.plusSeconds(120));

		assertThat(meter.getCreditBalanceWh()).isEqualTo(-500);
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW.plusSeconds(120));
	}

	@Test
	void creditThatWouldOverflowIsRefusedNotWrapped() {
		meter.changeCredit(Energy.ofWh(Long.MAX_VALUE), NOW);

		assertThatThrownBy(() -> meter.changeCredit(Energy.ofWh(1), NOW)).isInstanceOf(ArithmeticException.class);
		assertThat(meter.getCreditBalanceWh()).isEqualTo(Long.MAX_VALUE);
	}

	@Test
	void purchaseOnACutOffMeterAlwaysRestoresItEvenBelowTheThreshold() {
		meterIn(MeterStatus.CUTOFF);
		meter.changeCredit(Energy.ofWh(100), NOW);

		assertThat(meter.restoreAfterPurchase(Energy.ofWh(100), NOW.plusSeconds(5))).isTrue();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.ACTIVE);
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW.plusSeconds(5));
	}

	@Test
	void lowCreditMeterIsRestoredOnlyOnceAboveTheThreshold() {
		meterIn(MeterStatus.LOW_CREDIT);
		meter.changeCredit(Energy.ofWh(5_000), NOW);

		assertThat(meter.restoreAfterPurchase(Energy.ofWh(5_000), NOW)).isFalse();
		assertThat(meter.getStatus()).as("at the threshold is still low").isEqualTo(MeterStatus.LOW_CREDIT);

		meter.changeCredit(Energy.ofWh(1), NOW);
		assertThat(meter.restoreAfterPurchase(Energy.ofWh(1), NOW)).isFalse();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.ACTIVE);
	}

	@ParameterizedTest
	@EnumSource(value = MeterStatus.class, names = { "PROVISIONED", "ACTIVE", "TAMPER_SUSPECTED" })
	void purchaseLeavesOtherStatesAlone(MeterStatus status) {
		if (status != MeterStatus.PROVISIONED) {
			meterIn(status);
		}
		meter.changeCredit(Energy.ofWh(60_000), NOW);
		meter.changeCredit(Energy.ofWh(50_000), NOW);

		assertThat(meter.restoreAfterPurchase(Energy.ofWh(50_000), NOW)).isFalse();
		assertThat(meter.getStatus()).isEqualTo(status);
	}

	@Test
	void aPurchaseThatBringsASuspectedMetersCreditBackRestoresItsSupplyButNotItsState() {
		meterIn(MeterStatus.TAMPER_SUSPECTED);
		meter.changeCredit(Energy.ofWh(-200), NOW);
		assertThat(meter.supplyAllowed()).isFalse();

		meter.changeCredit(Energy.ofWh(1_000), NOW);

		assertThat(meter.restoreAfterPurchase(Energy.ofWh(1_000), NOW)).isTrue();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.TAMPER_SUSPECTED);
		assertThat(meter.supplyAllowed()).isTrue();
	}

	@Test
	void theFirstReadingIsOnlyABaselineAndPutsAnInstalledMeterInService() {
		meter.assignToUnit(UUID.randomUUID(), NOW);

		assertThat(meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW.plusSeconds(61)).billableWh()).isZero();
		assertThat(meter.getLastRegisterWh()).isEqualTo(52_000);
		assertThat(meter.getLastReadingAt()).isEqualTo(NOW.plusSeconds(60));
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.ACTIVE);
	}

	@Test
	void laterReadingsBillTheRiseInTheRegister() {
		meterIn(MeterStatus.ACTIVE);
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);

		assertThat(meter.recordReading(52_140, true, NOW.plusSeconds(120), NOW).billableWh()).isEqualTo(140);
		assertThat(meter.recordReading(52_140, true, NOW.plusSeconds(180), NOW).billableWh()).isZero();
		assertThat(meter.getLastRegisterWh()).isEqualTo(52_140);
	}

	@Test
	void anUninstalledMeterOnlyKeepsItsBaselineUpToDate() {
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);

		assertThat(meter.recordReading(52_500, true, NOW.plusSeconds(120), NOW).billableWh()).isZero();
		assertThat(meter.getLastRegisterWh()).isEqualTo(52_500);
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.PROVISIONED);
	}

	@Test
	void installationBillsOnlyFromTheReadingThatPutItInService() {
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);
		meter.assignToUnit(UUID.randomUUID(), NOW);

		assertThat(meter.recordReading(52_500, true, NOW.plusSeconds(120), NOW).billableWh()).as("taken while PROVISIONED").isZero();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.ACTIVE);
		assertThat(meter.recordReading(52_510, true, NOW.plusSeconds(180), NOW).billableWh()).isEqualTo(10);
	}

	@Test
	void aRegisterThatWentBackIsNotBilledBecomesTheBaselineAndIsSuspected() {
		meterIn(MeterStatus.ACTIVE);
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);

		assertThat(meter.recordReading(100, true, NOW.plusSeconds(120), NOW))
			.isEqualTo(new RecordedReading(0, TamperRule.REGISTER_DECREASE));
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.TAMPER_SUSPECTED);
		assertThat(meter.recordReading(130, true, NOW.plusSeconds(180), NOW))
			.as("billed from the new baseline, while suspected")
			.isEqualTo(new RecordedReading(30, null));
	}

	@ParameterizedTest
	@EnumSource(names = { "ACTIVE", "LOW_CREDIT", "CUTOFF" })
	void anOperationalMeterWhoseRegisterWentBackIsSuspected(MeterStatus status) {
		meterIn(status);
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);

		meter.recordReading(51_999, true, NOW.plusSeconds(120), NOW.plusSeconds(121));

		assertThat(meter.getStatus()).isEqualTo(MeterStatus.TAMPER_SUSPECTED);
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW.plusSeconds(121));
	}

	@Test
	void aSuspendedMeterWhoseRegisterWentBackIsOnlyReported() {
		meterIn(MeterStatus.ACTIVE);
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);
		meter.suspend(NOW);

		assertThat(meter.recordReading(100, true, NOW.plusSeconds(120), NOW).tamper())
			.isEqualTo(TamperRule.REGISTER_DECREASE);
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.SUSPENDED);
	}

	@Test
	void useOnACutOffMeterAfterItReportedItsRelayOpenIsBilledAndSuspected() {
		meterIn(MeterStatus.CUTOFF);
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);
		assertThat(meter.recordReading(52_040, false, NOW.plusSeconds(120), NOW))
			.as("drawn before the relay opened")
			.isEqualTo(new RecordedReading(40, null));
		assertThat(meter.recordReading(52_040, false, NOW.plusSeconds(180), NOW)).as("nothing drawn")
			.isEqualTo(new RecordedReading(0, null));
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.CUTOFF);

		assertThat(meter.recordReading(52_300, false, NOW.plusSeconds(240), NOW))
			.isEqualTo(new RecordedReading(260, TamperRule.CONSUMPTION_WHILE_CUTOFF));
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.TAMPER_SUSPECTED);
		assertThat(meter.getLastRelayClosed()).isFalse();
	}

	@Test
	void useWithTheRelayReportedOpenIsNoRuleUnlessTheMeterIsCutOff() {
		meterIn(MeterStatus.ACTIVE);
		meter.recordReading(52_000, false, NOW.plusSeconds(60), NOW);

		assertThat(meter.recordReading(52_100, false, NOW.plusSeconds(120), NOW).tamper()).isNull();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.ACTIVE);
	}

	@ParameterizedTest
	@CsvSource({ "-10, CUTOFF", "0, CUTOFF", "5000, LOW_CREDIT", "5001, ACTIVE" })
	void clearingASuspicionGoesToTheStateTheCreditCallsFor(long creditWh, MeterStatus expected) {
		meterIn(MeterStatus.TAMPER_SUSPECTED);
		meter.changeCredit(Energy.ofWh(creditWh), NOW);

		meter.clearTamper(NOW.plusSeconds(30));

		assertThat(meter.getStatus()).isEqualTo(expected);
		assertThat(meter.getUpdatedAt()).isEqualTo(NOW.plusSeconds(30));
	}

	@ParameterizedTest
	@EnumSource(names = { "ACTIVE", "CUTOFF", "SUSPENDED" })
	void onlyASuspectedMeterCanBeCleared(MeterStatus status) {
		meterIn(status);

		assertThatThrownBy(() -> meter.clearTamper(NOW)).isInstanceOf(IllegalStateTransitionException.class);
		assertThat(meter.getStatus()).isEqualTo(status);
	}

	@Test
	void aSuspectedMeterIsSuppliedWhileItHasCredit() {
		meterIn(MeterStatus.TAMPER_SUSPECTED);
		meter.changeCredit(Energy.ofWh(1), NOW);
		assertThat(meter.supplyAllowed()).isTrue();

		meter.suspend(NOW);
		assertThat(meter.supplyAllowed()).isTrue();
		meter.changeCredit(Energy.ofWh(-1), NOW);
		assertThat(meter.supplyAllowed()).as("suspended while suspected, out of credit").isFalse();
		meter.resume(NOW);
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.TAMPER_SUSPECTED);
		assertThat(meter.supplyAllowed()).isFalse();
	}

	@Test
	void aReadingNoNewerThanTheLastChangesNothing() {
		meterIn(MeterStatus.ACTIVE);
		meter.recordReading(52_000, true, NOW.plusSeconds(120), NOW);

		assertThat(meter.recordReading(51_000, true, NOW.plusSeconds(60), NOW).billableWh()).isZero();
		assertThat(meter.recordReading(53_000, true, NOW.plusSeconds(120), NOW).billableWh()).isZero();
		assertThat(meter.getLastRegisterWh()).isEqualTo(52_000);
		assertThat(meter.getLastReadingAt()).isEqualTo(NOW.plusSeconds(120));
	}

	@Test
	void aSuspendedMeterIsStillBilledAndStaysSuspended() {
		meterIn(MeterStatus.ACTIVE);
		meter.recordReading(52_000, true, NOW.plusSeconds(60), NOW);
		meter.suspend(NOW);

		assertThat(meter.recordReading(52_200, true, NOW.plusSeconds(120), NOW).billableWh()).isEqualTo(200);
		meter.changeCredit(Energy.ofWh(-10_000), NOW);
		assertThat(meter.enterLowCreditIfDue(NOW)).isFalse();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.SUSPENDED);
	}

	@Test
	void readingsAreRefusedForADecommissionedMeterOrANegativeRegister() {
		assertThatThrownBy(() -> meter.recordReading(-1, true, NOW, NOW)).isInstanceOf(IllegalArgumentException.class);
		meter.transitionTo(MeterStatus.DECOMMISSIONED, NOW);
		assertThatThrownBy(() -> meter.recordReading(1, true, NOW, NOW))
			.isInstanceOf(IllegalStateTransitionException.class);
	}

	@Test
	void anActiveMeterAtOrBelowItsThresholdEntersLowCredit() {
		meterIn(MeterStatus.ACTIVE);
		meter.changeCredit(Energy.ofWh(5_001), NOW);
		assertThat(meter.enterLowCreditIfDue(NOW)).isFalse();

		meter.changeCredit(Energy.ofWh(-1), NOW);
		assertThat(meter.enterLowCreditIfDue(NOW.plusSeconds(5))).isTrue();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.LOW_CREDIT);
		assertThat(meter.enterLowCreditIfDue(NOW)).as("only once").isFalse();
	}

	@Test
	void anActiveOrLowCreditMeterWithNoCreditLeftIsCutOffOnce() {
		meterIn(MeterStatus.ACTIVE);
		meter.changeCredit(Energy.ofWh(1), NOW);
		assertThat(meter.cutOffIfDue(NOW)).isFalse();

		meter.changeCredit(Energy.ofWh(-1), NOW);
		assertThat(meter.cutOffIfDue(NOW.plusSeconds(5))).isTrue();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.CUTOFF);
		assertThat(meter.cutOffIfDue(NOW)).as("only once").isFalse();
	}

	@Test
	void aLowCreditMeterThatGoesBelowZeroIsCutOff() {
		meterIn(MeterStatus.LOW_CREDIT);
		meter.changeCredit(Energy.ofWh(-250), NOW);

		assertThat(meter.cutOffIfDue(NOW)).isTrue();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.CUTOFF);
	}

	@Test
	void theSupplyIsOffWhenCutOffOrSuspendedWithoutCredit() {
		meterIn(MeterStatus.ACTIVE);
		meter.changeCredit(Energy.ofWh(100), NOW);
		assertThat(meter.supplyAllowed()).isTrue();

		meter.suspend(NOW);
		assertThat(meter.supplyAllowed()).as("a suspension leaves the power on").isTrue();
		meter.changeCredit(Energy.ofWh(-100), NOW);
		assertThat(meter.supplyAllowed()).as("but not past the credit").isFalse();

		meter.resume(NOW);
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.CUTOFF);
		assertThat(meter.supplyAllowed()).isFalse();
		meter.suspend(NOW);
		meter.changeCredit(Energy.ofWh(500), NOW);
		assertThat(meter.supplyAllowed()).as("suspended while cut off").isFalse();
		meter.transitionTo(MeterStatus.DECOMMISSIONED, NOW);
		assertThat(meter.supplyAllowed()).isFalse();
	}

	@Test
	void aSuspendedMeterIsNotCutOffWhileSuspended() {
		meterIn(MeterStatus.ACTIVE);
		meter.suspend(NOW);
		meter.changeCredit(Energy.ofWh(-100), NOW);

		assertThat(meter.cutOffIfDue(NOW)).isFalse();
		assertThat(meter.getStatus()).isEqualTo(MeterStatus.SUSPENDED);
	}

	private void meterIn(MeterStatus status) {
		meter.transitionTo(MeterStatus.ACTIVE, NOW);
		if (status != MeterStatus.ACTIVE) {
			meter.transitionTo(status, NOW);
		}
	}

}
