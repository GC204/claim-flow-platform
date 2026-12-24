CREATE TABLE claims (
    id UUID PRIMARY KEY,
    idempotency_key TEXT NOT NULL UNIQUE,
    payload_hash TEXT NOT NULL,
    policy_number TEXT NOT NULL,
    claimant_name TEXT NOT NULL,
    incident_date DATE NOT NULL,
    claimed_amount_cents BIGINT NOT NULL CHECK (claimed_amount_cents > 0),
    description TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE claim_view (
    claim_id UUID PRIMARY KEY REFERENCES claims(id),
    policy_number TEXT NOT NULL,
    claimant_name TEXT NOT NULL,
    incident_date DATE NOT NULL,
    claimed_amount_cents BIGINT NOT NULL,
    description TEXT NOT NULL,
    received_at TIMESTAMPTZ NOT NULL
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
