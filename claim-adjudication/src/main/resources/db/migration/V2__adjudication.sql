CREATE TABLE policy_catalog (
    policy_number TEXT PRIMARY KEY,
    term_start DATE NOT NULL,
    term_end DATE NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'CANCELLED')),
    coverage_limit_cents BIGINT NOT NULL CHECK (coverage_limit_cents > 0),
    deductible_cents BIGINT NOT NULL CHECK (deductible_cents >= 0),
    CHECK (term_start <= term_end)
);

INSERT INTO policy_catalog (
    policy_number, term_start, term_end, status, coverage_limit_cents, deductible_cents
) VALUES
    ('POL-100', DATE '2020-01-01', DATE '2030-12-31', 'ACTIVE', 100000, 1000),
    ('POL-200', DATE '2020-01-01', DATE '2025-12-31', 'ACTIVE', 1000, 10000),
    ('POL-300', DATE '2020-01-01', DATE '2030-12-31', 'CANCELLED', 100000, 1000);

CREATE TABLE decisions (
    id UUID PRIMARY KEY,
    claim_id UUID NOT NULL UNIQUE,
    source_event_id UUID NOT NULL,
    outcome TEXT NOT NULL CHECK (outcome IN ('APPROVED', 'DENIED')),
    reason_code TEXT,
    payable_amount_cents BIGINT,
    rule_trace JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CHECK (
        (outcome = 'APPROVED' AND reason_code IS NULL AND payable_amount_cents > 0)
        OR (outcome = 'DENIED' AND reason_code IS NOT NULL AND payable_amount_cents IS NULL)
    )
);

CREATE TABLE inbox (
    consumer_name TEXT NOT NULL,
    event_id UUID NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (consumer_name, event_id)
);

CREATE TABLE outbox (
    id UUID PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    aggregate_id UUID NOT NULL,
    event_type TEXT NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX outbox_pending_idx ON outbox(created_at) WHERE published_at IS NULL;

CREATE TABLE dead_letters (
    id UUID PRIMARY KEY,
    original_topic TEXT NOT NULL,
    event_id UUID,
    partition_key TEXT,
    payload TEXT NOT NULL,
    payload_hash TEXT NOT NULL,
    error_class TEXT NOT NULL,
    failure_type TEXT NOT NULL CHECK (failure_type IN ('POISON', 'TRANSIENT')),
    attempts INTEGER NOT NULL CHECK (attempts > 0),
    created_at TIMESTAMPTZ NOT NULL,
    replayed_at TIMESTAMPTZ,
    UNIQUE (original_topic, payload_hash)
);
