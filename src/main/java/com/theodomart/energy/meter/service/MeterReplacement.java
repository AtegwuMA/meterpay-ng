package com.theodomart.energy.meter.service;

import java.time.Instant;

/**
 * A meter taken out of service and the new one in its place (M7-07). The credit has not moved yet.
 *
 * @param replaced the old meter, decommissioned, with the credit it still holds
 * @param unbilledSince the old meter's newest reading, or when it was installed if it never reported. Use after this
 * was never measured
 * @param replacement the new meter, PROVISIONED on the same unit
 */
public record MeterReplacement(MeterView replaced, Instant unbilledSince, MeterView replacement) {

}
