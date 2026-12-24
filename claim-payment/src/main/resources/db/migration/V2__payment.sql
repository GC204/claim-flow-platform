CREATE TABLE payments (
    id UUID PRIMARY KEY,
    claim_id UUID NOT NULL UNIQUE,
    source_event_id UUID NOT NULL,
    correlation_id TEXT NOT NULL,
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'COMPLETED')),
    ledger_ref TEXT NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    CHECK ((status = 'PENDING' AND completed_at IS NULL)
        OR (status = 'COMPLETED' AND completed_at IS NOT NULL))
);

CREATE TABLE ledger_entries (
    id UUID PRIMARY KEY,
    reference TEXT NOT NULL UNIQUE,
    payment_id UUID NOT NULL UNIQUE REFERENCES payments(id),
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    posted_at TIMESTAMPTZ NOT NULL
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
