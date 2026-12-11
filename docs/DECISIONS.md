# ClearPlate — Architecture Decision Records (ADRs)

---

## ADR-001: Disable Open Session in View (`spring.jpa.open-in-view=false`)

- **Status:** Accepted
- **Context:** Spring Boot enables Open Session in View (OSIV) by default, holding a Hibernate `Session` and JDBC database connection open across the entire HTTP request lifecycle—including JSON serialization and controller view rendering.
- **Decision:** Explicitly set `spring.jpa.open-in-view: false`.
- **Rationale:**
  - Prevents accidental lazy-loading queries (`N+1` issues) during controller/Jackson serialization.
  - Releases HikariCP database connections immediately once the `@Transactional` service boundary finishes, which is critical under high-concurrency clearance rushes.
  - Enforces clean boundaries where controllers only serialize `record` DTOs mapped within the service/query layer.

---

## ADR-002: Enforce `ddl-auto=validate` with Flyway Migrations

- **Status:** Accepted
- **Context:** Hibernate's `ddl-auto=update` or `create` can silently alter schemas, drop/miss constraints, or diverge between environments, and cannot safely manage PostgreSQL-specific indexes, check constraints, or transactional outbox tables.
- **Decision:** Set `spring.jpa.hibernate.ddl-auto: validate` and manage all DDL exclusively via versioned SQL scripts in `src/main/resources/db/migration/` using Flyway.
- **Rationale:**
  - Guarantees deterministic, repeatable, and peer-reviewed database schemas across local Docker, Testcontainers integration tests, and production.
  - Ensures Hibernate entity mappings fail fast at startup if they drift from the Flyway-managed schema.
  - Supports PostgreSQL-native features (partial indexes, `CHECK` constraints, `TIMESTAMPTZ`, `JSONB`, and `FOR UPDATE` locking semantics) cleanly.

---

## ADR-003: Apache Kafka 3.8.1 in KRaft Mode (No ZooKeeper)

- **Status:** Accepted
- **Context:** ClearPlate uses an asynchronous event backbone (via the Transactional Outbox pattern) for stock updates, order lifecycle events, and notifications. Historically, running Kafka locally required a separate Apache ZooKeeper cluster.
- **Decision:** Run Apache Kafka 3.8.1 in **KRaft (Kafka Raft)** mode with combined `broker,controller` roles for local development and containerized environments.
- **Rationale:**
  - Eliminates the operational overhead and startup latency of a separate ZooKeeper container in `docker-compose.yml`.
  - Aligns with modern Apache Kafka architecture (ZooKeeper removal in Kafka 4.x).
  - Simplifies metadata quorum management and health checks while maintaining full Kafka protocol compatibility with `spring-kafka`.

---

## ADR-004: Store SHA-256 Hashed Refresh Tokens with Single-Use Rotation

- **Status:** Accepted
- **Context:** Refresh tokens are long-lived credentials stored in PostgreSQL (`refresh_tokens`). Storing plaintext refresh tokens in the database would allow an attacker with read access to database backups or SQL read replicas to immediately mint new access tokens.
- **Decision:** Generate high-entropy opaque refresh tokens (`SecureRandom`, 256 bits) returned to the client once, persist only their **SHA-256 hex digest** (`VARCHAR(64)`) in `refresh_tokens.token_hash`, and enforce **single-use rotation** under a row lock (`FOR UPDATE`) on `POST /api/v1/auth/refresh`.
- **Rationale:**
  - Because the raw refresh token already has 256 bits of cryptographic entropy, fast deterministic SHA-256 hashing is sufficient for `O(1)` indexed lookup without needing slow per-token salting (unlike user passwords, which still use BCrypt).
  - Rotating and revoking the previous refresh token on each `/refresh` call limits the blast radius of a leaked token and enables immediate rejection (`401`) if a revoked token is replayed.

---

## ADR-005: Standardize API Errors with RFC 7807 `ProblemDetail`

- **Status:** Accepted
- **Context:** Inconsistent ad-hoc error JSON structures across validation errors, domain conflicts, and Spring Security filter failures make client error handling brittle and risk leaking internal exception messages or stack traces.
- **Decision:** Centralize exception mapping in `@RestControllerAdvice` (`GlobalExceptionHandler`) and Spring Security's `AuthenticationEntryPoint`/`AccessDeniedHandler` to emit **RFC 7807 `ProblemDetail`** (`application/problem+json`) with stable `errorCode` and `timestamp` extension fields.
- **Rationale:**
  - Provides a uniform, standards-compliant error contract (`type`, `title`, `status`, `detail`, `instance`, `errorCode`, `timestamp`, plus `errors` on `400` validation failures).
  - Separates client-facing machine-readable codes (e.g., `EMAIL_ALREADY_EXISTS`, `REFRESH_TOKEN_REVOKED`, `VALIDATION_ERROR`) from internal stack traces logged server-side.

---

## ADR-006: Nearby Geo-Discovery via Bounding-Box Pre-Filter and Haversine in PostgreSQL

- **Status:** Accepted
- **Context:** Nearby clearance discovery (`GET /api/v1/listings/nearby`) must filter active stores and listings within a radius (`radiusKm`) and sort by distance without requiring PostGIS extensions in lightweight container environments.
- **Decision:** Compute a lat/lng bounding box in `ListingService` and execute a native PostgreSQL query applying `s.latitude BETWEEN :minLat AND :maxLat AND s.longitude BETWEEN :minLng AND :maxLng` before evaluating the spherical Haversine distance (`6371.0 * acos(LEAST(1.0, GREATEST(-1.0, ...)))`) and sorting by `distanceKm ASC`.
- **Rationale:**
  - Range predicates on `latitude` and `longitude` discard distant stores cheaply before trigonometric calculations run.
  - Clamping the `acos()` argument to `[-1.0, 1.0]` prevents PostgreSQL domain errors from IEEE-754 rounding when a store sits at the exact query coordinates.
  - Pure standard PostgreSQL SQL works identically across local Docker, Testcontainers `postgres:16-alpine`, and managed Postgres instances.

---

## ADR-007: Time-Decay Last-Hour Pricing with a 20% Original Price Floor

- **Status:** Accepted
- **Context:** As a listing approaches the end of its pickup window (`pickup_end`), unsold food becomes waste, so merchants benefit from automated final-30-minute markdowns without manually editing prices—while protecting against runaway negative or near-zero pricing.
- **Decision:** Implement a pure `DynamicPricingService` that applies an additional 15% discount off `clearancePriceCents` when `<= 30 minutes` remain before `pickupEnd`, floored at `20%` of `originalPriceCents` (and never exceeding `clearancePriceCents`).
- **Rationale:**
  - Keeping pricing calculation in a stateless, clock-injectable Java service guarantees deterministic unit testing and consistent `effectivePriceCents` computation across store views, nearby search, and future checkout locking.

---

## ADR-008: Eliminate N+1 Queries via Single-Query Native Projection and `JOIN FETCH`

- **Status:** Accepted
- **Context:** With `spring.jpa.open-in-view=false`, iterating over `ClearanceListing` entities and lazily accessing `listing.getStore().getName()` or `store.getOwner()` either triggers `N+1` queries or throws `LazyInitializationException`.
- **Decision:** Use a single native `JOIN` query returning a flat Spring Data interface projection (`NearbyListingProjection`) for nearby discovery, and `JOIN FETCH` JPQL queries for store/listing entity reads (`findActiveByStoreId`, `findByIdWithStoreAndOwner`, `findActiveByIdWithOwner`).
- **Rationale:**
  - Fetching a page of nearby listings executes at most 2 SQL statements (data query + count query) regardless of page size or number of distinct stores.
  - Prevents hidden lazy-loading round trips during flash-sale traffic spikes.

---

## ADR-009: Deadlock-Free Multi-Item Checkout via Sorted `PESSIMISTIC_WRITE` Locks

- **Status:** Accepted
- **Context:** During flash-sale clearance rushes, concurrent customers frequently check out carts containing overlapping items in different orders (e.g., `[Item A, Item B]` vs. `[Item B, Item A]`). Acquiring row locks in request order creates a circular wait and causes PostgreSQL deadlocks (`40P01`).
- **Decision:** Sort requested `listingId`s in deterministic ascending order and acquire `PESSIMISTIC_WRITE` (`SELECT ... FROM clearance_listings WHERE id IN :ids ORDER BY id ASC FOR UPDATE`) locks in a single SQL statement before checking availability or decrementing `available_qty`.
- **Rationale:**
  - Enforcing a strict global lock-acquisition order eliminates circular wait conditions, preventing multi-item checkout deadlocks at the database level.
  - Serializing updates only on the contested `clearance_listings` rows (without locking `stores` rows) guarantees zero overselling while keeping throughput high across distinct items.

---

## ADR-010: Persist `Idempotency-Key` Records Inside the Checkout Transaction

- **Status:** Accepted
- **Context:** Mobile clients retrying `POST /api/v1/orders` after network timeouts must not create duplicate reservations or double-decrement clearance stock.
- **Decision:** Store `(user_id, idempotency_key, request_hash, response_status, response_body)` in `idempotency_keys` within the **same `@Transactional` boundary** as stock decrement and order insertion.
- **Rationale:**
  - Guarantees atomicity: either both the order/stock change and idempotency record commit together, or both roll back together—preventing phantom idempotency entries or unrecorded orders.
  - Comparing SHA-256 `request_hash` detects accidental key reuse with a mutated payload and fails fast with `409 Conflict`.

---

## ADR-011: Multi-Instance-Safe Hold Expiry via `FOR UPDATE SKIP LOCKED`

- **Status:** Accepted
- **Context:** Unconfirmed `RESERVED` holds must expire after `app.order.hold-ttl-minutes` (5 minutes) and return stock to `ACTIVE` listings. When multiple service replicas run the scheduled expiry sweeper concurrently, naive `SELECT ... FOR UPDATE` queries would block workers on the same rows or double-restore stock.
- **Decision:** Query expired holds using `SELECT * FROM orders WHERE status = 'RESERVED' AND expires_at <= NOW() ORDER BY expires_at ASC LIMIT :batchSize FOR UPDATE SKIP LOCKED`, then restore listing stock under sorted `PESSIMISTIC_WRITE` locks and transition orders to `EXPIRED`.
- **Rationale:**
  - `SKIP LOCKED` allows multiple sweeper instances to process disjoint batches concurrently without lock contention or duplicate stock restoration.
  - Restoring listing stock in ascending `listingId` order ensures the sweeper cannot deadlock with active checkout transactions.

---

## ADR-012: Atomic Redis Lua Stock Gate with PostgreSQL Rollback Compensation

- **Status:** Accepted
- **Context:** In the v1 baseline benchmark, 180 oversell requests out of 200 concurrent checkout attempts waited on PostgreSQL `PESSIMISTIC_WRITE` row locks and HikariCP connections, pushing `p95` latency to `772.49 ms`.
- **Decision:** Seed `listing:stock:{listingId}` in Redis (TTL until `pickupEnd`) and evaluate an atomic multi-key Lua script (`reserve_stock.lua`) after the idempotency check and before opening the PostgreSQL write transaction. Fast-reject (`409 Conflict`) on `0`, fall back to PostgreSQL on `-1` (cache miss), and compensate via `INCRBY` (`release_stock.lua`, guarded by `EXISTS`) if the PostgreSQL transaction fails or rolls back.
- **Rationale:**
  - Rejects oversell bursts in sub-millisecond in-memory Redis execution without acquiring PostgreSQL row locks.
  - Preserves PostgreSQL as the durable source of truth: cache misses safely fall back to `PESSIMISTIC_WRITE`, and rollback/cancellation/expiry compensation keeps Redis aligned with committed DB stock.

---

## ADR-013: Live Stock SSE Feed Backed by Redis Pub/Sub

- **Status:** Accepted
- **Context:** Customers viewing a store's live clearance feed via Server-Sent Events (`GET /api/v1/stores/{storeId}/listings/stream`) may be connected to any API instance behind a load balancer, while reservations may commit on a different instance.
- **Decision:** Publish `StockUpdateEvent` payloads to the Redis Pub/Sub channel `clearplate:stock-updates` only **after** the PostgreSQL transaction commits (`TransactionSynchronizationManager`), and fan out events to connected `SseEmitter` clients via `RedisMessageListenerContainer`.
- **Rationale:**
  - Decouples SSE emitter registries across stateless replicas so every connected client receives live stock updates regardless of which instance processed the order.
  - Publishing `afterCommit` prevents phantom stock-change notifications if a database transaction rolls back.

---

## ADR-014: Transactional Outbox Pattern Instead of Direct `KafkaTemplate.send()`

- **Status:** Accepted
- **Context:** Calling `KafkaTemplate.send()` directly inside `@Transactional` business methods creates a dual-write hazard: if Kafka succeeds and the DB rolls back, downstream consumers act on nonexistent state; if the DB commits and Kafka fails, events are permanently lost.
- **Decision:** Persist `OutboxEvent` rows (`DROP_CREATED`, `ORDER_CONFIRMED`) in `outbox_events` within the **same ACID PostgreSQL transaction** as the domain mutation, then poll with `FOR UPDATE SKIP LOCKED` in `OutboxPublisher` to publish to Kafka (`acks=all`) and mark `PROCESSED`.
- **Rationale:**
  - Guarantees atomic persistence of domain state and outbox events with at-least-once Kafka delivery semantics.
  - Paired with `@RetryableTopic` and `.dlt` Dead-Letter Topics on `NotificationEventConsumer`, transient consumer failures retry cleanly without blocking healthy partitions.




