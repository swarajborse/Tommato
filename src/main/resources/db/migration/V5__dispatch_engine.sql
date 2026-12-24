-- Tomato Live - Phase 5 Asynchronous Dispatch Engine, Rider Offers & Concurrency Constraints
-- Additive migration preserving V1-V4. All timestamps stored in UTC via TIMESTAMPTZ.

ALTER TABLE orders
    ADD COLUMN assigned_rider_id UUID,
    ADD COLUMN assigned_at TIMESTAMPTZ,
    ADD COLUMN capacity_released BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT fk_orders_assigned_rider FOREIGN KEY (assigned_rider_id) REFERENCES riders (id) ON DELETE RESTRICT,
    ADD CONSTRAINT chk_orders_assigned_at_pair CHECK ((assigned_rider_id IS NULL) = (assigned_at IS NULL));

CREATE INDEX idx_orders_assigned_rider_status
    ON orders (assigned_rider_id, status)
    WHERE assigned_rider_id IS NOT NULL;

CREATE TABLE dispatch_workflows (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    current_attempt INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL,
    assigned_rider_id UUID,
    round_started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    next_retry_at TIMESTAMPTZ,
    last_failure_reason VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_dispatch_workflows_order UNIQUE (order_id),
    CONSTRAINT fk_dispatch_workflows_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT fk_dispatch_workflows_rider FOREIGN KEY (assigned_rider_id) REFERENCES riders (id) ON DELETE RESTRICT,
    CONSTRAINT chk_dispatch_workflow_status CHECK (
        status IN ('PENDING', 'OFFERING', 'ASSIGNED', 'EXHAUSTED', 'CANCELLED')
    ),
    CONSTRAINT chk_dispatch_workflow_attempt_bounds CHECK (current_attempt >= 0 AND max_attempts > 0)
);

CREATE INDEX idx_dispatch_workflows_status_retry
    ON dispatch_workflows (status, next_retry_at);

CREATE TABLE dispatch_offers (
    id UUID PRIMARY KEY,
    workflow_id UUID NOT NULL,
    order_id UUID NOT NULL,
    rider_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempt_number INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ,
    CONSTRAINT fk_dispatch_offers_workflow FOREIGN KEY (workflow_id) REFERENCES dispatch_workflows (id) ON DELETE CASCADE,
    CONSTRAINT fk_dispatch_offers_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT fk_dispatch_offers_rider FOREIGN KEY (rider_id) REFERENCES riders (id) ON DELETE RESTRICT,
    CONSTRAINT chk_dispatch_offer_status CHECK (
        status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'CANCELLED')
    ),
    CONSTRAINT chk_dispatch_offer_attempt_positive CHECK (attempt_number > 0),
    CONSTRAINT uq_dispatch_offers_workflow_attempt UNIQUE (workflow_id, attempt_number)
);

CREATE UNIQUE INDEX uq_dispatch_offers_one_pending_per_order
    ON dispatch_offers (order_id)
    WHERE status = 'PENDING';

CREATE UNIQUE INDEX uq_dispatch_offers_one_accepted_per_order
    ON dispatch_offers (order_id)
    WHERE status = 'ACCEPTED';

CREATE INDEX idx_dispatch_offers_rider_status_expires
    ON dispatch_offers (rider_id, status, expires_at);

CREATE INDEX idx_dispatch_offers_pending_expires
    ON dispatch_offers (expires_at)
    WHERE status = 'PENDING';

CREATE TABLE dispatch_outbox_events (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    dedupe_key VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    retry_count INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    locked_until TIMESTAMPTZ,
    last_error VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at TIMESTAMPTZ,
    CONSTRAINT uq_dispatch_outbox_dedupe_key UNIQUE (dedupe_key),
    CONSTRAINT fk_dispatch_outbox_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE,
    CONSTRAINT chk_dispatch_outbox_event_type CHECK (
        event_type IN ('ORDER_READY', 'OFFER_EXPIRED', 'OFFER_REJECTED', 'WORKFLOW_RETRY')
    ),
    CONSTRAINT chk_dispatch_outbox_status CHECK (
        status IN ('PENDING', 'PROCESSING', 'PROCESSED', 'DEAD_LETTER')
    ),
    CONSTRAINT chk_dispatch_outbox_retry_non_negative CHECK (retry_count >= 0)
);

CREATE INDEX idx_dispatch_outbox_poll
    ON dispatch_outbox_events (status, next_attempt_at, created_at);

CREATE TABLE dispatch_history (
    id UUID PRIMARY KEY,
    workflow_id UUID NOT NULL,
    order_id UUID NOT NULL,
    offer_id UUID,
    rider_id UUID,
    event_type VARCHAR(64) NOT NULL,
    details VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_dispatch_history_workflow FOREIGN KEY (workflow_id) REFERENCES dispatch_workflows (id) ON DELETE CASCADE,
    CONSTRAINT fk_dispatch_history_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE CASCADE
);

CREATE INDEX idx_dispatch_history_order_created
    ON dispatch_history (order_id, created_at, id);
