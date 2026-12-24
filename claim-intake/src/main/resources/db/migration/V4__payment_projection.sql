ALTER TABLE claim_view
    ADD COLUMN payment_id UUID,
    ADD COLUMN payment_status TEXT,
    ADD COLUMN ledger_ref TEXT,
    ADD COLUMN paid_at TIMESTAMPTZ;
