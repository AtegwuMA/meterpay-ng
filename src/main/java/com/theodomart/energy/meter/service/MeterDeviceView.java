package com.theodomart.energy.meter.service;

import java.util.UUID;

/**
 * What the credit push needs to reach a meter's device: how it is connected and the state the cloud has it in. Kept
 * apart from {@link MeterView}, which is an API response and should not carry vendor device ids to tenants.
 */
public record MeterDeviceView(UUID meterId, String gatewayType, String externalDeviceId, String status,
		boolean supplyAllowed) {

}
