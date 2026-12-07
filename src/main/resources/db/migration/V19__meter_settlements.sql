-- Settling a meter when its tenancy ends (DESIGN 17.10, M6-08). One row per ended tenancy whose unit has a meter.
-- The primary key makes a duplicate TenancyEnded harmless: the second insert finds the row and changes nothing.
CREATE TABLE meter_settlements (
    tenancy_id   UUID        PRIMARY KEY REFERENCES tenancies (id),
    meter_id     UUID        NOT NULL REFERENCES meters (id),
    tenant_id    UUID        NOT NULL REFERENCES users (id),
    landlord_id  UUID        NOT NULL REFERENCES users (id),
    -- When the tenancy ended. A reading taken after it, or with the relay open, is the meter's final reading.
    ended_at     TIMESTAMPTZ NOT NULL,
    status       VARCHAR(20) NOT NULL,
    -- READING: settled on the final reading. TIMEOUT: none came in time, settled on the last known reading.
    settled_from VARCHAR(20),
    refund_kobo  BIGINT,
    refunded_wh  BIGINT,
    settled_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL,

    CONSTRAINT ck_meter_settlements_status CHECK (status IN ('PENDING', 'SETTLED')),
    CONSTRAINT ck_meter_settlements_from CHECK (settled_from IN ('READING', 'TIMEOUT')),
    CONSTRAINT ck_meter_settlements_amounts CHECK (refund_kobo >= 0 AND refunded_wh >= 0),
    -- A settled row says how and when; a pending one says neither.
    CONSTRAINT ck_meter_settlements_settled CHECK ((status = 'SETTLED') = (settled_at IS NOT NULL
        AND settled_from IS NOT NULL AND refund_kobo IS NOT NULL AND refunded_wh IS NOT NULL)),
    CONSTRAINT ck_meter_settlements_unsettled CHECK (status = 'SETTLED' OR (settled_at IS NULL
        AND settled_from IS NULL AND refund_kobo IS NULL AND refunded_wh IS NULL))
);

-- Every reading looks up its meter's pending settlement, and the timeout job looks for old pending ones.
CREATE INDEX ix_meter_settlements_pending_meter ON meter_settlements (meter_id) WHERE status = 'PENDING';
CREATE INDEX ix_meter_settlements_pending_ended ON meter_settlements (ended_at) WHERE status = 'PENDING';
