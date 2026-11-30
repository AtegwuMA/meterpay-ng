-- The meter credit ledger in Wh (DESIGN 6.2, M5-02): every change to meters.credit_balance_wh, as it happened.
-- The balance on the meter is a running total kept for speed; these rows are the record.
CREATE TABLE meter_credit_entries (
    id               UUID        PRIMARY KEY,
    meter_id         UUID        NOT NULL REFERENCES meters (id),
    type             VARCHAR(20) NOT NULL,
    delta_wh         BIGINT      NOT NULL,
    balance_after_wh BIGINT      NOT NULL,
    -- What caused it: a purchase, a reading, an adjustment. Required, because it is also the idempotency key.
    reference_id     UUID        NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,

    CONSTRAINT ck_meter_credit_entries_type CHECK (type IN ('PURCHASE', 'CONSUMPTION', 'ADJUSTMENT')),
    -- A purchase only adds, consumption only takes away, and nothing records a change of zero.
    CONSTRAINT ck_meter_credit_entries_sign CHECK (
        (type = 'PURCHASE' AND delta_wh > 0)
        OR (type = 'CONSUMPTION' AND delta_wh < 0)
        OR (type = 'ADJUSTMENT' AND delta_wh <> 0)),
    -- One purchase credits once and one reading deducts once, however often the caller retries.
    CONSTRAINT uk_meter_credit_entries_reference UNIQUE (type, reference_id)
);

CREATE INDEX ix_meter_credit_entries_meter ON meter_credit_entries (meter_id, created_at);

-- Append-only, like the ledger and the payment log (V12, V13).
CREATE TRIGGER tr_meter_credit_entries_append_only
    BEFORE UPDATE OR DELETE ON meter_credit_entries
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_log_change();
