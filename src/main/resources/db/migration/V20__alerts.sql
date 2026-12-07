-- Alerts a landlord sees about their meters (DESIGN 6.2, M7-01). Raised by the alerting consumer from events on
-- energy.events.v1, one per event: the unique source_event_id makes a redelivered event harmless.
CREATE TABLE alerts (
    id               UUID        PRIMARY KEY,
    meter_id         UUID        NOT NULL REFERENCES meters (id),
    -- The meter's landlord when the alert was raised. A meter never changes landlord, so this is who may see it.
    landlord_id      UUID        NOT NULL REFERENCES users (id),
    type             VARCHAR(40) NOT NULL,
    severity         VARCHAR(20) NOT NULL,
    status           VARCHAR(20) NOT NULL,
    -- The payload of the event that raised it.
    details          JSONB       NOT NULL,
    source_event_id  UUID        NOT NULL,
    -- When the event happened, which is what the landlord cares about; created_at is when it was stored.
    raised_at        TIMESTAMPTZ NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    acknowledged_at  TIMESTAMPTZ,
    acknowledged_by  UUID        REFERENCES users (id),
    resolved_at      TIMESTAMPTZ,
    resolved_by      UUID        REFERENCES users (id),
    version          BIGINT      NOT NULL,

    CONSTRAINT uq_alerts_source_event UNIQUE (source_event_id),
    CONSTRAINT ck_alerts_type CHECK (type IN ('LOW_CREDIT', 'CUTOFF', 'SETTLED_WITHOUT_FINAL_READING')),
    CONSTRAINT ck_alerts_severity CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    CONSTRAINT ck_alerts_status CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED')),
    CONSTRAINT ck_alerts_acknowledged CHECK ((acknowledged_at IS NULL) = (acknowledged_by IS NULL)),
    CONSTRAINT ck_alerts_resolved CHECK ((resolved_at IS NULL) = (resolved_by IS NULL)
        AND (status = 'RESOLVED') = (resolved_at IS NOT NULL)),
    CONSTRAINT ck_alerts_open CHECK (status <> 'OPEN' OR acknowledged_at IS NULL)
);

-- The landlord's list, newest first, all of it or one status.
CREATE INDEX ix_alerts_landlord ON alerts (landlord_id, raised_at DESC);
CREATE INDEX ix_alerts_landlord_status ON alerts (landlord_id, status, raised_at DESC);
