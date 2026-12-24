-- Tomato Live - Phase 4 Rider Management Extensions (Capacity Usage, Operational Availability, Audit Timestamps)
-- Additive migration preserving V1-V3. High-frequency 5s coordinates live in Redis GEO, not PG rows.

ALTER TABLE riders
    ADD COLUMN assigned_order_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN availability_status VARCHAR(32) NOT NULL DEFAULT 'OFFLINE',
    ADD COLUMN operationally_available BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN last_seen_at TIMESTAMPTZ,
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    ADD CONSTRAINT chk_riders_assigned_count_non_negative CHECK (assigned_order_count >= 0),
    ADD CONSTRAINT chk_riders_assigned_lte_capacity CHECK (assigned_order_count <= capacity),
    ADD CONSTRAINT chk_riders_availability_status CHECK (
        availability_status IN ('AVAILABLE', 'BUSY', 'OFFLINE')
    );

CREATE INDEX idx_riders_dispatch_pool
    ON riders (active, availability_status, operationally_available, assigned_order_count);
