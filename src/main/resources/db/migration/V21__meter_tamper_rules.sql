-- Tamper rules (DESIGN 7.2, 8.3, M7-02).

-- The relay state the meter reported with its newest reading, null before its first. Consumption on a CUTOFF meter
-- after it already reported its relay open is the consumption-while-cutoff rule.
ALTER TABLE meters ADD COLUMN last_relay_closed BOOLEAN;

-- The tamper and reading gap alert types.
ALTER TABLE alerts DROP CONSTRAINT ck_alerts_type;
ALTER TABLE alerts ADD CONSTRAINT ck_alerts_type CHECK (type IN ('LOW_CREDIT', 'CUTOFF', 'SETTLED_WITHOUT_FINAL_READING',
    'TAMPER_REGISTER_DECREASE', 'TAMPER_CONSUMPTION_WHILE_CUTOFF', 'READING_GAP'));

-- The reading gap job looks for meters in service that have gone quiet.
CREATE INDEX ix_meters_last_reading_at ON meters (last_reading_at)
    WHERE status NOT IN ('PROVISIONED', 'DECOMMISSIONED');
