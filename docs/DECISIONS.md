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

