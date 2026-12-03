package com.theodomart.energy.vending.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * One purchase of energy, and its receipt (DESIGN 8.2). Inserted by {@code EnergyPurchaseRepository} with ON CONFLICT,
 * so the idempotency key decides between retries; read and later updated (status, M5-05) through JPA.
 */
@Entity
@Table(name = "energy_purchases")
public class EnergyPurchase {

	static final int MAX_CLIENT_KEY_LENGTH = 255;

	@Id
	private UUID id;

	@Column(name = "tenant_id", nullable = false, updatable = false)
	private UUID tenantId;

	@Column(name = "meter_id", nullable = false, updatable = false)
	private UUID meterId;

	@Column(name = "amount_kobo", nullable = false, updatable = false)
	private long amountKobo;

	@Column(name = "vat_basis_points", nullable = false, updatable = false)
	private int vatBasisPoints;

	@Column(name = "vat_kobo", nullable = false, updatable = false)
	private long vatKobo;

	@Column(name = "fee_kobo", nullable = false, updatable = false)
	private long feeKobo;

	@Column(name = "net_kobo", nullable = false, updatable = false)
	private long netKobo;

	@Column(name = "energy_wh", nullable = false, updatable = false)
	private long energyWh;

	@Column(name = "tariff_version_id", nullable = false, updatable = false)
	private UUID tariffVersionId;

	@Column(name = "journal_entry_id", nullable = false, updatable = false)
	private UUID journalEntryId;

	@Column(name = "idempotency_key", nullable = false, updatable = false)
	private String idempotencyKey;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private PurchaseStatus status;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Version
	private long version;

	protected EnergyPurchase() {
		// for JPA
	}

	/**
	 * SHA-256 of the tenant and the client's key, as hex, the same scheme as top-ups (DESIGN 7.1): two tenants who
	 * send the same key get separate purchases, and the stored key has a fixed length whatever the client sends.
	 *
	 * @throws IllegalArgumentException if the key is blank or longer than 255 characters
	 */
	public static String idempotencyKeyFor(UUID tenantId, String clientKey) {
		Objects.requireNonNull(tenantId, "tenantId");
		if (clientKey == null || clientKey.isBlank()) {
			throw new IllegalArgumentException("An Idempotency-Key is required");
		}
		if (clientKey.length() > MAX_CLIENT_KEY_LENGTH) {
			throw new IllegalArgumentException("Idempotency-Key is longer than " + MAX_CLIENT_KEY_LENGTH);
		}
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest((tenantId + ":" + clientKey).getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is missing from this JVM", ex);
		}
	}

	/**
	 * The meter's device has the credit (DESIGN 8.2 step 5). A repeat changes nothing, because the push is delivered
	 * at least once.
	 *
	 * @return false if it was already marked
	 * @throws IllegalStateException if the purchase was never waiting for a push
	 */
	public boolean markCreditPushed(Instant now) {
		if (status == PurchaseStatus.CREDIT_PUSHED) {
			return false;
		}
		if (status != PurchaseStatus.CREDIT_PUSH_PENDING) {
			throw new IllegalStateException("Purchase " + id + " is " + status + ", not waiting for a credit push");
		}
		status = PurchaseStatus.CREDIT_PUSHED;
		updatedAt = Objects.requireNonNull(now, "now").truncatedTo(ChronoUnit.MICROS);
		return true;
	}

	public UUID getId() {
		return id;
	}

	public UUID getTenantId() {
		return tenantId;
	}

	public UUID getMeterId() {
		return meterId;
	}

	public long getAmountKobo() {
		return amountKobo;
	}

	public int getVatBasisPoints() {
		return vatBasisPoints;
	}

	public long getVatKobo() {
		return vatKobo;
	}

	public long getFeeKobo() {
		return feeKobo;
	}

	public long getNetKobo() {
		return netKobo;
	}

	public long getEnergyWh() {
		return energyWh;
	}

	public UUID getTariffVersionId() {
		return tariffVersionId;
	}

	public UUID getJournalEntryId() {
		return journalEntryId;
	}

	public String getIdempotencyKey() {
		return idempotencyKey;
	}

	public PurchaseStatus getStatus() {
		return status;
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
		return o instanceof EnergyPurchase other && Objects.equals(id, other.getId());
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(id);
	}

	@Override
	public String toString() {
		return "EnergyPurchase[id=" + id + ", status=" + status + "]";
	}

}
