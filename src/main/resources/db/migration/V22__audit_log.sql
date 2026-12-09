-- The hash-chained audit log (DESIGN 6.2, ADR-0008, M7-04). Each row's hash covers the previous row's hash and the
-- row itself, so changing, removing or reordering any row breaks every hash after it (verified in M7-05).
CREATE TABLE audit_log (
    id           UUID        PRIMARY KEY,
    -- The chain's order. Writers hold one advisory lock while they read the newest hash and insert, so seq order is
    -- chain order.
    seq          BIGINT      GENERATED ALWAYS AS IDENTITY UNIQUE,
    -- The user who acted, or null for the system (a webhook, a settlement, the admin bootstrap). No foreign key: the
    -- record must not depend on any other table.
    actor_id     UUID,
    action       VARCHAR(60) NOT NULL,
    target_type  VARCHAR(40) NOT NULL,
    target_id    UUID        NOT NULL,
    payload      JSONB       NOT NULL,
    prev_hash    CHAR(64)    NOT NULL,
    hash         CHAR(64)    NOT NULL,
    occurred_at  TIMESTAMPTZ NOT NULL,

    CONSTRAINT uq_audit_log_hash UNIQUE (hash),
    -- One successor per row: two writers that somehow both read the same newest hash cannot both commit.
    CONSTRAINT uq_audit_log_prev_hash UNIQUE (prev_hash),
    CONSTRAINT ck_audit_log_hashes CHECK (hash ~ '^[0-9a-f]{64}$' AND prev_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX ix_audit_log_target ON audit_log (target_type, target_id);

-- Append only, as for the ledger (V12): the database refuses an UPDATE or DELETE from anywhere.
CREATE FUNCTION refuse_audit_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'audit_immutable: % on % is not allowed, the audit log is append only', TG_OP, TG_TABLE_NAME
        USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER tr_audit_log_immutable
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_audit_change();
