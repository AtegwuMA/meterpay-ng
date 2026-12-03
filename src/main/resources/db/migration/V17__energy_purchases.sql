-- A tenant's purchase of energy from their wallet (DESIGN 6.2, 8.2, M5-03). The row is also the receipt: it keeps
-- the split of the amount paid and the prices it was worked out with, as they stood at the time.
CREATE TABLE energy_purchases (
    id                UUID        PRIMARY KEY,
    tenant_id         UUID        NOT NULL REFERENCES users (id),
    meter_id          UUID        NOT NULL REFERENCES meters (id),
    amount_kobo       BIGINT      NOT NULL,
    vat_basis_points  INTEGER     NOT NULL,
    vat_kobo          BIGINT      NOT NULL,
    fee_kobo          BIGINT      NOT NULL,
    net_kobo          BIGINT      NOT NULL,
    energy_wh         BIGINT      NOT NULL,
    tariff_version_id UUID        NOT NULL REFERENCES tariff_versions (id),
    journal_entry_id  UUID        NOT NULL REFERENCES journal_entries (id),
    -- SHA-256 hex of the tenant and the client's Idempotency-Key header, as for top-ups (V13).
    idempotency_key   VARCHAR(64) NOT NULL,
    status            VARCHAR(30) NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL,
    version           BIGINT      NOT NULL,

    CONSTRAINT uk_energy_purchases_idempotency_key UNIQUE (idempotency_key),
    -- One money movement pays for one purchase.
    CONSTRAINT uk_energy_purchases_journal_entry UNIQUE (journal_entry_id),
    CONSTRAINT ck_energy_purchases_key_hex CHECK (idempotency_key ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_energy_purchases_status CHECK (status IN ('COMPLETED', 'CREDIT_PUSH_PENDING', 'CREDIT_PUSHED')),
    CONSTRAINT ck_energy_purchases_amount CHECK (amount_kobo > 0),
    CONSTRAINT ck_energy_purchases_vat_rate CHECK (vat_basis_points >= 0),
    -- VAT or the fee can round to nothing on a small amount; the landlord's share and the energy never can, because
    -- a purchase that buys no energy is refused.
    CONSTRAINT ck_energy_purchases_parts CHECK (vat_kobo >= 0 AND fee_kobo >= 0 AND net_kobo > 0),
    CONSTRAINT ck_energy_purchases_parts_sum CHECK (vat_kobo + fee_kobo + net_kobo = amount_kobo),
    CONSTRAINT ck_energy_purchases_energy CHECK (energy_wh > 0)
);

-- Purchase history per meter (GET /meters/{id}/purchases) and per tenant, newest first.
CREATE INDEX ix_energy_purchases_meter ON energy_purchases (meter_id, created_at);
CREATE INDEX ix_energy_purchases_tenant ON energy_purchases (tenant_id, created_at);
