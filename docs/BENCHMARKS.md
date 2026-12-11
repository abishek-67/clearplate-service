# ClearPlate (`clearplate-service`) — Performance Benchmarks

This document tracks measured load-test baselines for **v1 (PostgreSQL-only)** and future **v2 (Redis Lua Gate + Geo-Cache + Kafka)** comparisons.

---

## 1. Test Environment & Hardware

- **Host CPU:** 12th Gen Intel Core i5-12450H (8 cores / 12 logical processors)
- **OS & Runtime:** Windows 11, Java `25.0.1` (bytecode target Java 21), Spring Boot `3.4.1`, HikariCP (`maximum-pool-size: 20`, `minimum-idle: 5`)
- **Docker Environment:** Docker Desktop `4.102.0` / Engine `29.10.1` (WSL 2 backend: 12 CPUs, ~7.61 GiB memory)
- **Containers:** `postgres:16-alpine` (`16.16`), `redis:7-alpine`, `apache/kafka:3.8.1` (KRaft), `grafana/k6:latest`

---

## 2. Exact Commands Run

```powershell
# 1. Start infrastructure
docker compose up -d

# 2. Package and start clearplate-service locally on port 8080
mvn -q -DskipTests package
java -jar target/clearplate-service-0.0.1-SNAPSHOT.jar

# 3. Run nearby read load test (50 VUs, 20s)
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -v "${PWD}/loadtest:/scripts" grafana/k6 run /scripts/nearby-read-load.js

# 4. Run flash-sale checkout contention test (50 VUs, 200 iterations, 20 units)
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -v "${PWD}/loadtest:/scripts" grafana/k6 run /scripts/flash-checkout-load.js
```

*(Note: Because a pre-existing local Windows PostgreSQL 18 instance was bound to IPv4 port `5432`, the local benchmark process connected to the `clearplate-postgres` container via `DB_URL=jdbc:postgresql://localhost:5433/clearplate` through a temporary `alpine/socat` bridge.)*

---

## 3. Baseline vs. v2 Comparison

### A. Nearby Geo-Discovery Read Load (`GET /api/v1/listings/nearby`, 50 VUs × 20s)

| Metric | v1 (PostgreSQL-only Baseline) | v2 (Redis Lua Gate + Geo-Cache + Kafka) |
| --- | --- | --- |
| Total Requests (`GET /nearby`) | `27,562` | TBD (Milestone 6) |
| Throughput | `1,341.39 iterations/s` (`1,344.12 req/s` overall) | TBD (Milestone 6) |
| p50 Latency (`med`) | `33.50 ms` | TBD (Milestone 6) |
| p95 Latency | `59.22 ms` | TBD (Milestone 6) |
| p99 Latency | `76.82 ms` | TBD (Milestone 6) |
| Max Latency | `115.95 ms` | TBD (Milestone 6) |
| Non-200 Error Rate | `0.00%` (`0 / 27,562`) | TBD (Milestone 6) |

### B. Flash-Sale Checkout Contention (`POST /api/v1/orders`, 50 VUs, 200 iterations for `totalQty = 20`)

| Metric | v1 (PostgreSQL-only Baseline) | v2 (Redis Lua Gate + Geo-Cache + Kafka) |
| --- | --- | --- |
| `orders_created_201` | `20` | TBD (Milestone 6) |
| `orders_conflict_409` | `180` | TBD (Milestone 6) |
| `orders_error_5xx` | `0` | TBD (Milestone 6) |
| Oversells (`availableQty` after run) | `0` (`availableQty == 0`, `SOLD_OUT`) | TBD (Milestone 6) |
| Throughput (200 flash iterations) | `~111 req/s` during 1.8s flash window (`45.69 req/s` incl. setup) | TBD (Milestone 6) |
| p50 Latency (`http_req_duration`) | `297.58 ms` | TBD (Milestone 6) |
| p95 Latency (`http_req_duration`) | `772.49 ms` | TBD (Milestone 6) |
| p99 Latency (`http_req_duration`) | `849.10 ms` | TBD (Milestone 6) |

**v1 Bottleneck Observation:** Under flash-sale contention, all 200 requests (including the 180 requests that fail with `409 Conflict`) acquire JDBC connections from the 20-connection HikariCP pool and queue behind PostgreSQL `PESSIMISTIC_WRITE` row locks on the hot `clearance_listings` row, driving `http_req_duration` p95 up to `772.49 ms`. An atomic Redis Lua fast-path gate in Milestone 6 will reject oversell requests in sub-millisecond cache memory before touching PostgreSQL.

---

## 4. PostgreSQL `EXPLAIN (ANALYZE, BUFFERS)` — Nearby Listings Query

Query tested against `101` rows in `clearance_listings` and `10` stores in `stores` (`lat=12.9716`, `lng=77.5946`, `radiusKm=5`, `LIMIT 20`):

- **Planning Time:** `1.469 ms`
- **Execution Time:** `0.345 ms`
- **Buffers:** `shared hit=31` (100% shared buffer cache hits, zero disk reads)
- **Plan Summary:**
  - `Limit` -> `Sort` using `top-N heapsort` (`Memory: 29kB`) on computed Haversine `distanceKm ASC, cl.pickup_end ASC`.
  - `Nested Loop` joining `clearance_listings cl` (`100` active unexpired rows) with `stores s` via **`Memoize`** (`Cache Key: cl.store_id`, `Hits: 90, Misses: 10`) over **`Index Scan using stores_pkey`** with the bounding-box (`latitude BETWEEN ... AND longitude BETWEEN ...`) and Haversine radius predicates.
  - Because `clearance_listings` currently spans only 5 heap pages (`101` rows, `100` matching), PostgreSQL's cost planner chooses a `Seq Scan` on `clearance_listings` rather than an index scan; `idx_listings_store_status` `(store_id, status, pickup_end)` is in place for selective store queries and larger dataset sizes.
