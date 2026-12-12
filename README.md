# ClearPlate (`clearplate-service`)

[![CI](https://github.com/abishek-67/clearplate-service/actions/workflows/ci.yml/badge.svg)](https://github.com/abishek-67/clearplate-service/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot 3.4](https://img.shields.io/badge/Spring%20Boot-3.4.1-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)
![Redis 7](https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white)
![Apache Kafka](https://img.shields.io/badge/Apache%20Kafka-3.8.1%20KRaft-231F20?logo=apachekafka&logoColor=white)

**ClearPlate** (`clearplate-service`) is a production-grade, pluggable **Last-Hour Food Clearance microservice** that lets food merchants publish surplus **exact menu items** with **real-time live stock**, automated time-decay markdowns, and deadlock-free flash-sale checkout before end-of-day spoilage.

---

## Architecture

```mermaid
flowchart LR
    Client["Client / Mobile / Swagger"] --> Corr["CorrelationIdFilter (X-Request-Id MDC)"]
    Corr --> Sec["RateLimitFilter (Redis Lua) & JWT Auth"]
    Sec --> App["Spring Boot 3.4 Service (Java 21)"]

    App -->|"Lua Gate / 15s Geo-Cache"| Redis["Redis 7 (Lua + Cache + Pub/Sub)"]
    Redis -->|"Pub/Sub clearplate:stock-updates"| SSE["SSE Live Stock Feed (/listings/stream)"]
    SSE --> Client

    App -->|"Sorted PESSIMISTIC_WRITE & SKIP LOCKED"| PG["PostgreSQL 16 + Flyway"]
    App -->|"Same ACID Tx: outbox_events"| PG
    PG -->|"OutboxPoller (SKIP LOCKED)"| Kafka["Apache Kafka 3.8.1 (KRaft)"]
    Kafka -->|"clearplate.drops.created / orders.confirmed"| Consumer["NotificationEventConsumer + .dlt"]
```

---

## Core Engineering Problems Solved

- **Zero-Oversell, Deadlock-Free Multi-Item Checkout:** Sorts requested `listingId`s in deterministic ascending order before acquiring PostgreSQL `PESSIMISTIC_WRITE` locks (`SELECT ... FOR UPDATE`), eliminating circular-wait deadlocks under concurrent opposite-order carts.
- **Atomic Redis Lua Gate + Rollback Compensation:** Evaluates multi-key stock availability in Redis (`reserve_stock.lua`) before touching PostgreSQL row locks—fast-rejecting oversell bursts with `409 Conflict` (`INSUFFICIENT_STOCK`), falling back to PostgreSQL on cache misses, and compensating via `INCRBY` (`release_stock.lua`) on DB rollbacks, cancellations, or hold expirations.
- **Transactional Idempotency (`Idempotency-Key`):** Persists SHA-256 request hashes and serialized responses inside the **same** PostgreSQL checkout transaction so retries replay the exact original `orderId` without double-decrementing stock, while key reuse with mutated payloads fails with `409 Conflict`.
- **N+1-Free Geo-Discovery & Time-Decay Pricing:** Combines a lat/lng bounding-box pre-filter with a PostgreSQL Haversine projection query (verified `<= 2` SQL statements via Hibernate Statistics), backed by a 15-second Redis geo-cache and `DynamicPricingService` (extra 15% final-30-minute markdown floored at 20% of original price).
- **Multi-Instance Safe Hold Expiry & Live Stock SSE:** Expires unconfirmed 5-minute holds via `FOR UPDATE SKIP LOCKED` and broadcasts `afterCommit` stock deltas over Redis Pub/Sub to stateless `SseEmitter` streams.
- **Reliable Event Streaming (Transactional Outbox + DLQ):** Writes `DROP_CREATED` and `ORDER_CONFIRMED` events to `outbox_events` in the same database transaction as business mutations, relaying them to Kafka KRaft (`acks=all`) with `@RetryableTopic` and `.dlt` Dead-Letter Topics.

Deep dives: [Architecture Overview](docs/ARCHITECTURE.md) | [Architecture Decision Records (ADRs)](docs/DECISIONS.md) | [Benchmark Report](docs/BENCHMARKS.md)

---

## Measured k6 Benchmarks (v1 Baseline vs. v2 Redis + Kafka)

### Nearby Geo-Discovery Read Load (`50 VUs × 20s`, `GET /api/v1/listings/nearby`)

| Metric | v1 (PostgreSQL-only) | v2 (Redis Geo-Cache + Keep-Alive) | Delta |
| --- | --- | --- | --- |
| Total Requests | `27,562` | `37,275` | **`+35.2%`** |
| Throughput | `1,341.39 iterations/s` (`1,344.12 req/s`) | `1,748.57 iterations/s` (`1,751.19 req/s`) | **`+30.4%`** |
| p50 Latency | `33.50 ms` | `22.27 ms` | **`-33.5%`** |
| p95 Latency | `59.22 ms` | `56.10 ms` | **`-5.3%`** |
| Non-200 Error Rate | `0.00%` | `0.00%` | `0.00%` |

### Flash-Sale Checkout Contention (`50 VUs`, `200` iterations competing for `20` units)

| Metric | v1 (PostgreSQL-only) | v2 (Redis Lua Gate + Kafka) | Delta |
| --- | --- | --- | --- |
| `orders_created_201` / `409` / `5xx` | `20` / `180` / `0` | `20` / `180` / `0` | `0` oversells |
| Flash Phase Burst Throughput | `1.8 s` (`~111 req/s`) | `0.8 s` (`~250 req/s`) | **`2.25x` burst** |
| p50 Latency (`http_req_duration`) | `297.58 ms` | `68.22 ms` | **`-77.1%` (`4.36x` faster)** |
| p95 Latency (`http_req_duration`) | `772.49 ms` | `510.64 ms` | **`-33.9%`** |
| p99 Latency (`http_req_duration`) | `849.10 ms` | `704.62 ms` | **`-17.0%`** |

---

## Quickstart

### 1. Run Full Stack with One Command
```bash
docker compose --profile full up --build
```
- **Swagger UI:** http://localhost:8080/swagger-ui.html
- **OpenAPI Spec:** http://localhost:8080/v3/api-docs
- **Health Probe:** http://localhost:8080/actuator/health

### 2. Run Automated Tests (Testcontainers: PostgreSQL 16 + Redis 7 + Kafka 3.8.1)
```bash
mvn test
```

### 3. Run k6 Load Benchmarks via Docker
```bash
# Start infra + app locally first:
docker compose up -d
mvn spring-boot:run

# Run read and flash-checkout benchmarks (see loadtest/README.md for Windows PowerShell):
docker run --rm -i --add-host=host.docker.internal:host-gateway -e BASE_URL=http://host.docker.internal:8080 -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/nearby-read-load.js
docker run --rm -i --add-host=host.docker.internal:host-gateway -e BASE_URL=http://host.docker.internal:8080 -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/flash-checkout-load.js
```
