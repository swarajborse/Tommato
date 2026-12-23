-- Tomato Live - Phase 3 Payment Foundation, Webhook Events & Audit Log
-- Additive migration preserving V1 and V2. All timestamps stored in UTC via TIMESTAMPTZ.

CREATE TABLE payments (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    provider VARCHAR(50) NOT NULL,
    provider_payment_id VARCHAR(128),
    amount NUMERIC(12, 2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paid_at TIMESTAMPTZ,
    CONSTRAINT fk_payments_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE RESTRICT,
    CONSTRAINT chk_payments_amount_positive CHECK (amount > 0),
    CONSTRAINT chk_payments_currency_format CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_payments_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_payments_paid_at_when_succeeded CHECK (status <> 'SUCCEEDED' OR paid_at IS NOT NULL)
);

CREATE INDEX idx_payments_order_id ON payments (order_id);
CREATE UNIQUE INDEX uq_payments_order_succeeded ON payments (order_id) WHERE status = 'SUCCEEDED';
CREATE UNIQUE INDEX uq_payments_provider_payment_id ON payments (provider_payment_id) WHERE provider_payment_id IS NOT NULL;

CREATE TABLE payment_webhook_events (
    id UUID PRIMARY KEY,
    provider_event_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    processing_status VARCHAR(32) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at TIMESTAMPTZ,
    failure_reason VARCHAR(500),
    CONSTRAINT uq_payment_webhook_events_provider_event_id UNIQUE (provider_event_id),
    CONSTRAINT chk_webhook_processing_status CHECK (
        processing_status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'FAILED')
    )
);

CREATE INDEX idx_webhook_events_status_received ON payment_webhook_events (processing_status, received_at);

CREATE TABLE payment_webhook_attempts (
    id UUID PRIMARY KEY,
    provider_event_id VARCHAR(128),
    event_type VARCHAR(100),
    payload_hash VARCHAR(64),
    outcome VARCHAR(64) NOT NULL,
    details VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_webhook_attempts_event_created ON payment_webhook_attempts (provider_event_id, created_at);
