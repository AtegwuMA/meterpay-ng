-- Replacing a meter (DESIGN 17.1, M7-07). One row is one installation: a replaced meter keeps its row and its unit, and
-- the new device is a new row on the same unit. Together with tenancies, these two times say who had which meter when.
ALTER TABLE meters
    ADD COLUMN assigned_at TIMESTAMPTZ,
    ADD COLUMN decommissioned_at TIMESTAMPTZ;

-- Meters assigned before this column existed: the audit log knows when, from M7-04 on. For older ones the best known
-- time is when the meter was registered.
UPDATE meters m
SET assigned_at = COALESCE(
        (SELECT a.occurred_at FROM audit_log a
         WHERE a.target_type = 'METER' AND a.target_id = m.id AND a.action = 'METER_ASSIGNED'
         ORDER BY a.seq LIMIT 1),
        m.created_at)
WHERE m.unit_id IS NOT NULL;

-- Nothing could decommission a meter before this, so this is only for rows changed by hand.
UPDATE meters SET decommissioned_at = updated_at WHERE status = 'DECOMMISSIONED';

ALTER TABLE meters
    ADD CONSTRAINT ck_meters_assigned_at CHECK ((unit_id IS NULL) = (assigned_at IS NULL)),
    ADD CONSTRAINT ck_meters_decommissioned_at CHECK ((status = 'DECOMMISSIONED') = (decommissioned_at IS NOT NULL));

-- Unique only among meters still in use, so a unit can have a history of meters and a refurbished device can be
-- registered again. The names stay, because the application reads them to say which rule a write broke.
ALTER TABLE meters
    DROP CONSTRAINT uk_meters_unit_id,
    DROP CONSTRAINT uk_meters_serial_number;
CREATE UNIQUE INDEX uk_meters_unit_id ON meters (unit_id) WHERE status <> 'DECOMMISSIONED';
CREATE UNIQUE INDEX uk_meters_serial_number ON meters (serial_number) WHERE status <> 'DECOMMISSIONED';
-- One device, one meter in use: two rows sharing a device would each be billed for its readings.
CREATE UNIQUE INDEX uk_meters_device ON meters (gateway_type, external_device_id) WHERE status <> 'DECOMMISSIONED';
-- A unit's whole history, for refunds that reach back to purchases on a replaced meter.
CREATE INDEX ix_meters_unit_id ON meters (unit_id);

ALTER TABLE alerts DROP CONSTRAINT ck_alerts_type;
ALTER TABLE alerts ADD CONSTRAINT ck_alerts_type CHECK (type IN ('LOW_CREDIT', 'CUTOFF', 'SETTLED_WITHOUT_FINAL_READING',
    'TAMPER_REGISTER_DECREASE', 'TAMPER_CONSUMPTION_WHILE_CUTOFF', 'READING_GAP', 'METER_REPLACED_UNBILLED_GAP'));
