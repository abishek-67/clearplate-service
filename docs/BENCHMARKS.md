# ClearPlate (`clearplate-service`) — Performance Benchmarks

This document tracks measured load-test baselines for **v1 (PostgreSQL-only)** and **v2 (Redis Lua Gate + Geo-Cache + Kafka)**.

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

| Metric | v1 (PostgreSQL-only Baseline) | v2 (Redis Lua Gate + Geo-Cache + Kafka) | Delta (v1 -> v2) |
| --- | --- | --- | --- |
| Total Requests (`GET /nearby`) | `27,562` | `37,275` | **`+35.2%`** |
| Throughput | `1,341.39 iterations/s` (`1,344.12 req/s` overall) | `1,748.57 iterations/s` (`1,751.19 req/s` overall) | **`+30.4%`** |
| Avg Latency (`nearby_req_duration`) | `35.23 ms` | `26.29 ms` | **`-25.4%`** |
| p50 Latency (`med`) | `33.50 ms` | `22.27 ms` | **`-33.5%`** |
| p95 Latency | `59.22 ms` | `56.10 ms` | **`-5.3%`** |
| p99 Latency | `76.82 ms` | `99.92 ms` | `+23.10 ms` (under +35% higher RPS) |
| Non-200 Error Rate | `0.00%` (`0 / 27,562`) | `0.00%` (`0 / 37,275`) | `0.00%` |

### B. Flash-Sale Checkout Contention (`POST /api/v1/orders`, 50 VUs, 200 iterations for `totalQty = 20`)

| Metric | v1 (PostgreSQL-only Baseline) | v2 (Redis Lua Gate + Geo-Cache + Kafka) | Delta (v1 -> v2) |
| --- | --- | --- | --- |
| `orders_created_201` | `20` | `20` | Exact (`0` oversells) |
| `orders_conflict_409` | `180` | `180` | Exact |
| `orders_error_5xx` | `0` | `0` | `0` |
| Oversells (`availableQty` after run) | `0` (`availableQty == 0`, `SOLD_OUT`) | `0` (`availableQty == 0`, `SOLD_OUT`) | `0` |
| Flash Phase Duration & Throughput | `1.8 s` (`~111 req/s` burst, `45.69 req/s` incl. setup) | `0.8 s` (`~250 req/s` burst, `57.89 req/s` incl. setup) | **`2.25x` burst throughput** |
| Avg Latency (`http_req_duration`) | `335.18 ms` | `112.56 ms` | **`-66.4%`** |
| p50 Latency (`http_req_duration`) | `297.58 ms` | `68.22 ms` | **`-77.1%` (4.36x faster)** |
| p95 Latency (`http_req_duration`) | `772.49 ms` | `510.64 ms` | **`-33.9%`** |
| p99 Latency (`http_req_duration`) | `849.10 ms` | `704.62 ms` | **`-17.0%`** |

**Why v2 Improved:**
1. **Atomic Redis Lua Gate (`reserve_stock.lua`):** In v1, all 200 flash requests queued behind PostgreSQL `PESSIMISTIC_WRITE` row locks on the hot `clearance_listings` row. In v2, the 180 oversell requests are rejected in-memory by Redis Lua (`409 INSUFFICIENT_STOCK`) before opening a PostgreSQL write transaction or acquiring row locks, cutting flash-phase duration from `1.8s` to `0.8s` and dropping `p50` checkout latency by **77.1%** (`297.58 ms` -> `68.22 ms`).
2. **15s Nearby Redis Read Cache (`NearbyCacheService`) + Keep-Alive Tuning:** Eliminated repetitive PostgreSQL Haversine scans during read bursts while maintaining `O(1)` version-bump invalidation on stock changes, increasing read throughput by **30.4%** (`1,341.39/s` -> `1,748.57/s`) and reducing `p50` latency by **33.5%** (`33.50 ms` -> `22.27 ms`).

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
