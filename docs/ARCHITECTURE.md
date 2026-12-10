# ClearPlate (`clearplate-service`) — System Architecture

## 1. Domain Overview

ClearPlate is a **Last-Hour Food Clearance** microservice connecting food merchants with nearby customers to sell surplus exact menu items during end-of-day clearance windows before spoilage.

Unlike "mystery bag" marketplaces, ClearPlate tracks **exact menu items** (item-level SKU, price, discount window, and remaining units) with **real-time live stock** guarantees under concurrent flash-sale demand.

---

## 2. Package-by-Feature Layout

All code resides under `com.clearplate.clearance`:

- `auth`: User registration, JWT authentication, and role-based access control (`CUSTOMER`, `MERCHANT`, `ADMIN`).
- `store`: Merchant store onboarding, operating/clearance hours, and store metadata.
- `listing`: Exact menu item clearance listings, pickup windows, and live stock tracking.
- `order`: Multi-item reservation/hold lifecycle, confirmation, pickup completion, and expiry/cancellation.
- `outbox`: Transactional Outbox persistence and reliable Kafka event relay.
- `common`: RFC 7807 `ProblemDetail` exception handling, shared configuration, and utility types.

---

## 3. Core Architectural Mechanisms

### Exact Menu Items & Live Stock
Each clearance listing represents a concrete menu item with explicit `total_quantity` and `available_quantity` bounds enforced in PostgreSQL. Stock updates happen atomically inside database transactions and synchronize with fast-path edge state.

### Redis Lua Gate (Fast-Path Admission)
Before hitting PostgreSQL on hot clearance items, an atomic Redis Lua script validates and decrements fast-path stock counters (and enforces per-user rate/hold limits). This sheds oversell contention at the cache layer while PostgreSQL remains the durable source of truth.

### Sorted Pessimistic Locking (Deadlock Prevention)
When an order reserves multiple listing items in a single transaction, listing IDs are **sorted deterministically** before acquiring `SELECT ... FOR UPDATE` pessimistic write locks in PostgreSQL. Acquiring row locks in a consistent global order prevents circular wait conditions and eliminates deadlocks under concurrent multi-item checkouts.

### Idempotency
Order creation and state-mutating endpoints accept an `Idempotency-Key` header backed by stored request/response records (scoped by user and operation). Retries caused by network timeouts safely return the original outcome without double-decrementing stock or creating duplicate orders.

### Hold Expiry & Live Stock Updates via SSE
Placed reservations enter a temporary `HELD` state governed by `app.order.hold-ttl-minutes` (default: `5` minutes). Unconfirmed holds expire automatically, releasing stock back to the pool. Customers and merchant dashboards subscribe to **Server-Sent Events (SSE)** streams for real-time live stock and listing status updates.

### Transactional Outbox & Apache Kafka
Domain state changes (e.g., `OrderHeld`, `OrderConfirmed`, `OrderExpired`, `StockUpdated`) are written to an `outbox_events` table in the **same PostgreSQL ACID transaction** as the business state change. A background relay publishes pending outbox events to Apache Kafka (KRaft, `acks=all`) with at-least-once delivery semantics, decoupling downstream notifications, analytics, and SSE fan-out from request latency.
