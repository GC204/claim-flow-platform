ALTER TABLE claim_view
    ADD COLUMN decision_outcome TEXT,
    ADD COLUMN reason_code TEXT,
    ADD COLUMN rule_trace JSONB,
    ADD COLUMN payable_amount_cents BIGINT,
    ADD COLUMN decided_at TIMESTAMPTZ;

CREATE TABLE inbox (
    consumer_name TEXT NOT NULL,
    event_id UUID NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (consumer_name, event_id)
);
