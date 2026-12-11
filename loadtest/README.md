# ClearPlate k6 Load Tests

Load-test suite for measuring ClearPlate (`clearplate-service`) read throughput and flash-sale checkout concurrency.

## Prerequisites

1. Start PostgreSQL, Redis, and Kafka:
   ```powershell
   docker compose up -d
   ```
2. Start `clearplate-service` on port `8080`:
   ```powershell
   mvn spring-boot:run
   ```

## Run with Docker (`grafana/k6`, no local k6 install required)

### PowerShell (Windows / macOS Docker Desktop)

**Nearby Read Load Test (50 VUs, 20s):**
```powershell
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -v "${PWD}/loadtest:/scripts" grafana/k6 run /scripts/nearby-read-load.js
```

**Flash Checkout Contention Test (50 VUs, 200 shared iterations for 20 units):**
```powershell
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -v "${PWD}/loadtest:/scripts" grafana/k6 run /scripts/flash-checkout-load.js
```

### Linux / Bash (with `--add-host`)

```bash
docker run --rm -i --add-host=host.docker.internal:host-gateway -e BASE_URL=http://host.docker.internal:8080 -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/nearby-read-load.js
docker run --rm -i --add-host=host.docker.internal:host-gateway -e BASE_URL=http://host.docker.internal:8080 -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/flash-checkout-load.js
```

## Run Natively (if `k6` is installed locally)

```bash
k6 run -e BASE_URL=http://localhost:8080 loadtest/nearby-read-load.js
k6 run -e BASE_URL=http://localhost:8080 loadtest/flash-checkout-load.js
```
