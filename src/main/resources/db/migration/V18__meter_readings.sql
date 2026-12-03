-- Meter readings (DESIGN 6.2, 8.3, M6-01), one partition per calendar month in UTC.
-- The primary key is the DESIGN unique key: a meter reports once per instant, so a reading delivered twice is
-- refused by the key (ingestion uses ON CONFLICT DO NOTHING). Postgres requires the partition column in every unique
-- key of a partitioned table, and (meter_id, read_at) has it, so no surrogate id is needed.
CREATE TABLE meter_readings (
    meter_id     UUID        NOT NULL REFERENCES meters (id),
    -- The device's cumulative register. Consumption is the difference between two readings (8.3).
    register_wh  BIGINT      NOT NULL,
    voltage_dv   INTEGER,
    power_w      INTEGER,
    relay_closed BOOLEAN     NOT NULL,
    -- When the meter took the reading, by its own clock. received_at is when we stored it.
    read_at      TIMESTAMPTZ NOT NULL,
    received_at  TIMESTAMPTZ NOT NULL,

    CONSTRAINT pk_meter_readings PRIMARY KEY (meter_id, read_at),
    CONSTRAINT ck_meter_readings_register CHECK (register_wh >= 0),
    CONSTRAINT ck_meter_readings_voltage CHECK (voltage_dv >= 0),
    CONSTRAINT ck_meter_readings_power CHECK (power_w >= 0)
) PARTITION BY RANGE (read_at);

-- Creates the partition for the UTC month containing month_start, if it is missing. Returns whether it created one.
-- The migration and the scheduled job (MeterReadingPartitionJob) both call this, so the naming and the bounds are
-- defined once. A transaction-level advisory lock serialises callers, so two instances never create the same
-- partition at the same moment (which fails on the catalog's own unique keys). A caller that waited on the lock can
-- still miss the winner's table in its catalog lookup, so "already exists" is caught and answered as not created.
CREATE FUNCTION ensure_meter_readings_partition(month_start DATE) RETURNS BOOLEAN
    LANGUAGE plpgsql AS $$
DECLARE
    first_day DATE := date_trunc('month', month_start)::date;
    partition_name TEXT := 'meter_readings_' || to_char(first_day, 'YYYY_MM');
BEGIN
    -- "MPREADNG" in ASCII, to be recognisable in pg_locks.
    PERFORM pg_advisory_xact_lock(5571043196458520135);
    IF to_regclass(partition_name) IS NOT NULL THEN
        RETURN FALSE;
    END IF;
    EXECUTE format('CREATE TABLE %I PARTITION OF meter_readings FOR VALUES FROM (%L) TO (%L)',
        partition_name,
        first_day::timestamp AT TIME ZONE 'UTC',
        (first_day + INTERVAL '1 month')::timestamp AT TIME ZONE 'UTC');
    RETURN TRUE;
EXCEPTION
    WHEN duplicate_table THEN
        RETURN FALSE;
END;
$$;

-- This month and the next three. From then on the job keeps three months ahead. There is no default partition: a
-- reading for a month without one is refused rather than parked where a later partition could not be attached.
DO $$
BEGIN
    FOR i IN 0..3 LOOP
        PERFORM ensure_meter_readings_partition(
            (date_trunc('month', now() AT TIME ZONE 'UTC') + make_interval(months => i))::date);
    END LOOP;
END;
$$;
