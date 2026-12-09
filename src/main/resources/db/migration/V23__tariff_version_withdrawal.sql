-- A landlord may withdraw a version before it starts (DESIGN 6.2, M7-04a). Set once, by one conditional UPDATE; the
-- rest of the row stays as it was created.
ALTER TABLE tariff_versions ADD COLUMN withdrawn_at TIMESTAMPTZ;

-- Only before it starts: a version that has been in force may have priced a purchase, so it must stay.
ALTER TABLE tariff_versions
    ADD CONSTRAINT ck_tariff_versions_withdrawn_before_start CHECK (withdrawn_at IS NULL OR withdrawn_at < effective_from);

-- One live version per start time, so a withdrawn moment can be scheduled again. Same name as the constraint it
-- replaces, so the 409 for a clash is still recognised by name. The predicate matches the active version lookup,
-- which this index still serves.
ALTER TABLE tariff_versions DROP CONSTRAINT uk_tariff_versions_plan_effective_from;
CREATE UNIQUE INDEX uk_tariff_versions_plan_effective_from ON tariff_versions (plan_id, effective_from)
    WHERE withdrawn_at IS NULL;
