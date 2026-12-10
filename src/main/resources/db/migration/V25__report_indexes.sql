-- For the revenue report (DESIGN 9, M8-03): the refunds of a month by meter, and what each took from the landlord.
-- Partial, so ordinary purchases and readings pay nothing to keep them.
CREATE INDEX ix_meter_settlements_settled ON meter_settlements (meter_id, settled_at) WHERE status = 'SETTLED';
CREATE INDEX ix_journal_entries_refund_reference ON journal_entries (reference_id) WHERE entry_type = 'REFUND';
