package com.theodomart.energy.common.openapi;

import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;

/** The sections of the API docs, in the order a reader needs them. */
public final class ApiTags {

	public static final String AUTH = "Auth";

	public static final String PROPERTY = "Buildings and tenancies";

	public static final String TARIFFS = "Tariffs";

	public static final String METERS = "Meters";

	public static final String WALLET = "Wallet and top-ups";

	public static final String VENDING = "Buying energy";

	public static final String ALERTS = "Alerts";

	public static final String REPORTS = "Reports";

	public static final String ADMIN = "Admin";

	public static final String WEBHOOKS = "Webhooks";

	static final List<Tag> ALL = List.of(tag(AUTH, "Accounts, sign-in and tokens"),
			tag(PROPERTY, "A landlord's buildings and units, and who lives in them"),
			tag(TARIFFS, "What a building charges per kWh, and from when"),
			tag(METERS, "Registering, assigning, suspending and replacing meters, and their readings"),
			tag(WALLET, "A tenant's money and how it is paid in"),
			tag(VENDING, "Turning wallet money into meter credit"),
			tag(ALERTS, "What needs a landlord's attention"),
			tag(REPORTS, "Monthly consumption and revenue of a building"),
			tag(ADMIN, "Checks on the platform's books and audit log"),
			tag(WEBHOOKS, "Called by the payment provider, not by clients"));

	private ApiTags() {
	}

	private static Tag tag(String name, String description) {
		return new Tag().name(name).description(description);
	}

}
