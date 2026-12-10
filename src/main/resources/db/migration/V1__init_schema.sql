-- ClearPlate V1 initial schema
-- All timestamps are UTC (TIMESTAMPTZ); primary keys use UUID.

CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    full_name     VARCHAR(150) NOT NULL,
    role          VARCHAR(32)  NOT NULL CHECK (role IN ('CUSTOMER', 'STORE_OWNER', 'ADMIN')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE refresh_tokens (
    id         UUID PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked    BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE stores (
    id           UUID PRIMARY KEY,
    owner_id     UUID          NOT NULL REFERENCES users(id),
    name         VARCHAR(150)  NOT NULL,
    address      VARCHAR(500)  NOT NULL,
    latitude     NUMERIC(9, 6) NOT NULL,
    longitude    NUMERIC(9, 6) NOT NULL,
    closing_time TIME          NOT NULL,
    is_active    BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE TABLE clearance_listings (
    id                    UUID PRIMARY KEY,
    store_id              UUID         NOT NULL REFERENCES stores(id),
    item_name             VARCHAR(150) NOT NULL,
    description           TEXT,
    original_price_cents  INTEGER      NOT NULL CHECK (original_price_cents > 0),
    clearance_price_cents INTEGER      NOT NULL CHECK (clearance_price_cents > 0 AND clearance_price_cents <= original_price_cents),
    total_qty             INTEGER      NOT NULL CHECK (total_qty > 0),
    available_qty         INTEGER      NOT NULL CHECK (available_qty >= 0 AND available_qty <= total_qty),
    pickup_start          TIMESTAMPTZ  NOT NULL,
    pickup_end            TIMESTAMPTZ  NOT NULL,
    status                VARCHAR(32)  NOT NULL,
    version               BIGINT       NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE orders (
    id          UUID PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users(id),
    store_id    UUID        NOT NULL REFERENCES stores(id),
    status      VARCHAR(32) NOT NULL,
    total_cents INTEGER     NOT NULL CHECK (total_cents >= 0),
    pickup_otp  VARCHAR(6),
    expires_at  TIMESTAMPTZ NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE order_items (
    id                      UUID PRIMARY KEY,
    order_id                UUID    NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    listing_id              UUID    NOT NULL REFERENCES clearance_listings(id),
    quantity                INTEGER NOT NULL CHECK (quantity > 0),
    locked_unit_price_cents INTEGER NOT NULL CHECK (locked_unit_price_cents > 0)
);

CREATE TABLE idempotency_keys (
    id              UUID PRIMARY KEY,
    user_id         UUID         NOT NULL REFERENCES users(id),
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    response_status INTEGER      NOT NULL,
    response_body   TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_user_key UNIQUE (user_id, idempotency_key)
);

CREATE TABLE outbox_events (
    id             UUID PRIMARY KEY,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id   UUID        NOT NULL,
    event_type     VARCHAR(64) NOT NULL,
    payload        JSONB       NOT NULL,
    status         VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at   TIMESTAMPTZ
);

-- Composite and partial indexes
CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id);
CREATE INDEX idx_stores_owner ON stores (owner_id);
CREATE INDEX idx_listings_store_status ON clearance_listings (store_id, status, pickup_end);
CREATE INDEX idx_orders_status_expires ON orders (expires_at) WHERE status = 'RESERVED';
CREATE INDEX idx_orders_user_created ON orders (user_id, created_at DESC);
CREATE INDEX idx_outbox_pending ON outbox_events (created_at) WHERE status = 'PENDING';
