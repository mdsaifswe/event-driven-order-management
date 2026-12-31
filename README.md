# High-Throughput Event-Driven Order & Inventory Management System

A production-minded Java 21 / Spring Boot 3.x backend demonstrating database concurrency control, API and consumer idempotency, the Transactional Outbox Pattern with Apache Kafka, non-authoritative Redis cache-aside reads, Prometheus/Grafana observability, and reproducible k6 load benchmarks.

---

## 1. Project Overview

This system is a **single modular Spring Boot monolith** backed by PostgreSQL 16 (source of truth), Apache Kafka 3.9 (KRaft mode, asynchronous order processing), Redis 7 (read-heavy product caching), and Prometheus + Grafana (observability).

## 2. Business Problem

E-commerce order intake must stay fast and reliable under traffic spikes while guaranteeing two strict invariants:
1. **Never oversell inventory** — even under concurrent requests or multi-product orders.
2. **Never double-process** — neither duplicate HTTP retries (`Idempotency-Key`) nor at-least-once Kafka redeliveries may create duplicate orders or reserve/release stock twice.

## 3. Technology Stack

- **Backend:** Java 21, Spring Boot 3.4.5 (Web, Data JPA, Validation, Kafka, Redis, Actuator)
- **Database & Migrations:** PostgreSQL 16, Flyway
- **Messaging:** Apache Kafka 3.9 (KRaft mode)
- **Caching:** Redis 7
- **Observability:** Micrometer, Prometheus, Grafana
- **Testing & Benchmarking:** JUnit 5, Mockito, Testcontainers, k6
- **API Docs & Containers:** Springdoc OpenAPI / Swagger UI, Docker, Docker Compose

## 4. Architecture Diagram

```mermaid
flowchart LR
    Client["HTTP Client / k6"] --> API["REST Controllers"]
    API --> Product["Product Module"]
    API --> Order["Order Module"]
    Order --> Idem["Idempotency Module"]
    Product <-->|cache-aside, non-authoritative| Redis[("Redis 7")]
    Product --> PG[("PostgreSQL 16 (Source of Truth)")]
    Order --> PG
    Idem --> PG
    Order -->|same DB TX| Outbox[("outbox_events")]
    Publisher["Outbox Publisher (leased batch)"] -->|FOR UPDATE SKIP LOCKED| Outbox
    Publisher -->|publish outside TX| Kafka[["Kafka: order-created"]]
    Kafka --> Consumer["Order Processing Consumer"]
    Consumer -->|single DB TX| Processed[("processed_events")]
    Consumer -->|single DB TX| Inventory["Inventory Module"]
    Inventory --> PG
    Consumer -->|retries exhausted| DLT[["Kafka: order-processing-dlt"]]
    App["Actuator / Micrometer"] --> Prom["Prometheus"] --> Graf["Grafana"]
```

## 5. Package Structure

```text
com.example.ordermanagement
├── common         # CorrelationIdFilter, GlobalExceptionHandler, ErrorResponse, PageResponse
├── product        # Product entity, repository, ProductService, ProductCacheService, ProductController
├── inventory      # InventoryRepository (atomic SQL), InventoryService (sorted locking)
├── order          # Order/OrderItem entities, OrderService, OrderProcessingService, OrderController, mapper, DTOs
├── idempotency    # IdempotencyKey entity, repository, IdempotencyService (SHA-256 canonical hash)
├── outbox         # OutboxEventRecord, OutboxRepository (SKIP LOCKED), OutboxService, OutboxPublisher
├── messaging      # KafkaTopicConfig, OrderCreatedEvent, OrderEventProducer, OrderCreatedConsumer, ProcessedEventRepository
└── monitoring     # OrderMetrics, OutboxMetrics
```

## 6. Database Schema

Managed via Flyway migrations (`src/main/resources/db/migration/`):
- `V1__baseline.sql` — Baseline marker
- `V2__create_products.sql` — `products` (`price >= 0`, `available_stock >= 0` `CHECK` constraints, indexes on `created_at DESC` and `name`)
- `V3__create_orders_and_idempotency.sql` — `orders` (`status` check constraint, indexes on `(customer_id, created_at DESC)` and `(status, created_at DESC)`), `order_items` (`quantity > 0`, `UNIQUE (order_id, product_id)`), `idempotency_keys` (`UNIQUE (idempotency_key)`)
- `V4__create_outbox_and_processed_events.sql` — `outbox_events` (`JSONB` payload, partial index `idx_outbox_claimable` on `(next_attempt_at, created_at) WHERE status IN ('PENDING', 'PROCESSING')`), `processed_events` (`event_id PK`)

## 7. Order Lifecycle

```mermaid
stateDiagram-v2
    [*] --> PENDING : POST /api/orders (202 Accepted)
    PENDING --> CONFIRMED : Consumer reserves all items
    PENDING --> FAILED : Permanent business failure (insufficient stock)
    PENDING --> CANCELLED : POST /cancel wins before consumer
    CONFIRMED --> CANCELLED : POST /cancel (releases stock once)
    FAILED --> [*]
    CANCELLED --> [*]
```

## 8. Event Flow

```mermaid
sequenceDiagram
    participant C as Client
    participant API as Order API
    participant DB as PostgreSQL
    participant Pub as Outbox Publisher
    participant K as Kafka (order-created)
    participant Con as OrderCreatedConsumer

    C->>API: POST /api/orders (Idempotency-Key)
    API->>DB: TX1: orders(PENDING) + order_items + idempotency_keys + outbox_events
    DB-->>API: COMMIT
    API-->>C: 202 Accepted

    loop Scheduled Polling (200ms)
        Pub->>DB: TX2: Claim batch (FOR UPDATE SKIP LOCKED + lease)
        DB-->>Pub: COMMIT
        Pub->>K: Send event (key = orderId)
        K-->>Pub: Broker ACK
        Pub->>DB: TX3: Mark PUBLISHED
    end

    K->>Con: Deliver event (manual ACK)
    Con->>DB: TX4: processed_events + lock order + reserve sorted SKUs -> CONFIRMED
    DB-->>Con: COMMIT
    Con-->>K: Acknowledge offset
```

## 9. Transactional Outbox Pattern

- Orders and `outbox_events` rows are committed in the **same PostgreSQL transaction** (`Propagation.MANDATORY`).
- `OutboxPublisher` claims due rows in a short transaction using `FOR UPDATE SKIP LOCKED` and a 30-second `claimed_until` lease, commits immediately, and publishes to Kafka **outside** any database transaction.
- **Delivery guarantee:** **At-least-once**. A crash after Kafka broker ACK but before `markPublished` commits will cause the lease to expire and re-publish the event; `processed_events` makes this safe.
- See [ADR-001](docs/adr/001-transactional-outbox.md).

## 10. Inventory Concurrency Strategy

- Stock deductions use atomic conditional SQL updates (`UPDATE products SET available_stock = available_stock - ? WHERE id = ? AND available_stock >= ?`), backed by `CHECK (available_stock >= 0)`.
- Multi-product orders always sort items by `product_id` ascending to prevent deadlocks.
- Any `0`-row update throws `InsufficientStockException`, rolling back prior item updates and marking the order `FAILED`.
- Async reservation and `POST /api/orders/{id}/cancel` both lock the `orders` row (`SELECT ... FOR UPDATE`), ensuring strict ordering per order ID and preventing confirmation after cancellation or double stock release.
- See [ADR-002](docs/adr/002-inventory-concurrency-control.md).

## 11. API Idempotency

- `POST /api/orders` requires `Idempotency-Key`.
- `IdempotencyService` computes a canonical SHA-256 hash over `customerId` and `productId`-sorted items.
- Concurrent identical requests race on `INSERT INTO idempotency_keys ... ON CONFLICT (idempotency_key) DO NOTHING`: the loser rolls back its speculative order and returns the winner's committed order. Reusing a key with a different payload returns `409 Conflict`.

## 12. Kafka Consumer Idempotency

- `processed_events` (`event_id UUID PRIMARY KEY`) is inserted inside the same transaction as order locking and inventory reservation (`ON CONFLICT (event_id) DO NOTHING`).
- Duplicate events skip business logic and acknowledge the Kafka offset.
- See [ADR-003](docs/adr/003-consumer-idempotency.md).

## 13. Retry and DLT Behavior

- **Permanent business failures** (`InsufficientStockException`): recorded as `FAILED` on the order, marked in `processed_events`, and acknowledged (never retried or sent to DLT).
- **Transient infrastructure failures** (`TransientDataAccessException`, `TransactionException`): rolled back without acknowledging, routed through Spring Kafka non-blocking `@RetryableTopic` (4 attempts with exponential backoff: 1s → 2s → 4s), then to `order-processing-dlt`.

## 14. Redis Caching Strategy

- `ProductCacheService` implements cache-aside for `GET /api/products/{id}` with a 60s TTL (`cache.products.ttl-seconds`).
- Evicts affected product keys **post-commit** on product updates, stock updates, inventory reservation, and confirmed order cancellation.
- Any Redis error is caught, counted in `redis_failures_total`, and falls back transparently to PostgreSQL.
- See [ADR-004](docs/adr/004-redis-cache-aside.md).

## 15. Monitoring and Grafana Dashboard

- **Actuator endpoints:** `/actuator/health/readiness`, `/actuator/prometheus`, `/swagger-ui.html`
- **Custom Micrometer metrics:**
  - Business: `orders_created_total`, `orders_confirmed_total`, `orders_failed_total`, `orders_cancelled_total`, `inventory_reservation_failures_total`
  - Outbox: `outbox_pending_count`, `outbox_oldest_pending_age_seconds`, `outbox_published_total`, `outbox_publication_failures_total`, `outbox_publication_delay_seconds`
  - Cache: `cache_hits_total{cache="products"}`, `cache_misses_total{cache="products"}`, `redis_failures_total{cache="products"}`
  - Kafka: `kafka_order_consumed_total`, `kafka_order_failures_total`, `kafka_order_dlt_total`
- **Correlation logging:** `CorrelationIdFilter` propagates `X-Correlation-ID` into MDC alongside `orderId` and `eventId`.
- **Grafana:** Auto-provisioned Prometheus datasource and `Order & Inventory Management Overview` dashboard (`monitoring/grafana/`).

### Screenshots

#### Grafana — Order & Inventory Management Overview
![Grafana Dashboard](docs/images/grafana-dashboard.png)

#### Swagger UI — REST API Endpoints
![Swagger UI](docs/images/swagger-ui.png)

## 16. Testing Strategy

- **Unit tests (26 passing):** `OrderManagementApplicationTests`, `ProductServiceTest`, `ProductCacheServiceTest`, `IdempotencyServiceTest`, `InventoryServiceTest`, `OrderServiceTest`, `OrderProcessingServiceTest`, `OutboxPublisherTest`, `OrderCreatedConsumerTest`.
- **Testcontainers integration & concurrency tests:** `ProductControllerIntegrationTest`, `InventoryConcurrencyIntegrationTest` (Tests A, B, E, F).
- **Live Docker stack verification:** End-to-end API, Flyway `v1`–`v4`, concurrent idempotency (10 parallel requests → 1 order), 40-way limited stock concurrency (10 units → 10 `CONFIRMED`, 30 `FAILED`, stock `0`), multi-product rollback, idempotent cancellation, Redis eviction & Redis-down fallback, Prometheus metrics, and Grafana provisioning.

## 17. Failure & Recovery Scenarios

| # | Scenario | Persisted State | Recovery & Correctness |
|---|---|---|---|
| 1 | App crashes before outbox publish | `orders(PENDING)`, `outbox_events(PENDING)` | Restarted/peer publisher claims and publishes `PENDING` event; consumer processes once. |
| 2 | Crash after Kafka ACK, before `PUBLISHED` update | `outbox_events(PROCESSING)` with expired `claimed_until` | Lease expires; peer/restarted publisher re-publishes; `processed_events` deduplicates on consumer. |
| 3 | Duplicate Kafka event delivered | `processed_events` already has `event_id` | `ON CONFLICT DO NOTHING` returns 0; consumer skips business logic and ACKs offset. |
| 4 | Temporary DB outage | TX rolls back (`processed_events` not persisted) | Offset not ACKed; `@RetryableTopic` retries non-blockingly with exponential backoff. |
| 5 | Temporary Kafka outage | `outbox_events` stays `PENDING` with incremented `retry_count` | `OutboxPublisher` retries with exponential backoff (`next_attempt_at`) once Kafka recovers. |
| 6 | Consumer exhausts retries | Order remains `PENDING` | Message routed to `order-processing-dlt` (`kafka_order_dlt_total` incremented) for inspection/replay. |
| 7 | Redis unavailable | PostgreSQL unaffected | `ProductCacheService` catches exception, increments `redis_failures_total`, falls back to PostgreSQL. |
| 8 | Concurrent competition for last stock | Single-row conditional `UPDATE` serializes in PG | At most `available_stock` orders succeed; others fail cleanly (`CHECK available_stock >= 0`). |
| 9 | Instance crashes holding outbox lease | `claimed_until` set in `outbox_events` | Once `claimed_until <= NOW()`, another instance reclaims via `FOR UPDATE SKIP LOCKED`. |
| 10 | Cancellation races with async reservation | Both lock `orders` (`FOR UPDATE`) | Cancel-first → `CANCELLED`, consumer skips; Reserve-first → `CONFIRMED` then `CANCELLED` + single stock release. |

## 18. Performance Benchmark Methodology

Benchmarks were executed using `grafana/k6` inside Docker on the Compose network (`BASE_URL=http://app:8080`) against the full running stack.

- **Host Environment:** Windows 11, 11th Gen Intel Core i3-1115G4 (2 physical cores / 4 logical processors), 7.74 GB RAM.
- **Configuration:** PostgreSQL 16 (HikariCP max pool 20), Kafka 3.9 (6 partitions on `order-created`), Redis 7 (60s TTL), Outbox poll interval 200ms / batch size 50.
- **Scripts:** `benchmarks/k6/workload-*.js`

## 19. Actual Benchmark Results

| Workload | VUs / Duration | Throughput | p50 Latency | p95 Latency | p99 Latency | Error Rate |
|---|---|---|---|---|---|---|
| **A: Product Reads (Redis ON)** | 50 VUs / 30s | **750.15 req/s** | 39.82 ms | 217.22 ms | 394.17 ms | 0.00% (22,647 reqs) |
| **A: Product Reads (Redis OFF)** | 50 VUs / 30s | **898.36 req/s** | 26.17 ms | 137.39 ms | 435.49 ms | 0.00% (28,201 reqs) |
| **B: Order Creation (`202`)** | 50 VUs / 30s | **118.69 req/s** | 346.40 ms | 921.58 ms | 2.08 s | 0.00% (3,605 reqs) |
| **C: Mixed (80% Read / 20% Write)** | 50 VUs / 30s | **212.43 req/s** | 78.43 ms | 659.64 ms | 4.35 s | 0.00% (6,692 reqs) |
| **D: Async End-to-End** | 20 VUs / 200 iters | 113.13 HTTP req/s | — | — | — | 0.00% HTTP (avg completion 10.65s behind B/C outbox backlog) |

**Observations:**
1. On a 2-core laptop with an uncontended single-row PK lookup, PostgreSQL serves `products` from shared buffers faster than Redis Lettuce + Jackson JSON serialization on average (`898` vs `750` req/s), though Redis reduced tail p99 (`394 ms` vs `435 ms`) and protects PostgreSQL connection pools under heavier catalog queries.
2. Order creation (`118.69 req/s`, 0% errors) performs multiple synchronous writes (`orders`, `order_items`, `idempotency_keys`, `outbox_events`) inside TX1 on 2 CPU cores shared across all 6 containers.
3. Workload D ran immediately after Workloads B and C queued ~4,900 events into `outbox_events`, illustrating sequential single-publisher outbox backlog draining (`batchSize=50`, `pollInterval=200ms`).

## 20. Local Setup & Execution

```bash
# 1. Optional: configure ports/passwords
cp .env.example .env

# 2. Build and start all services
docker compose up -d --build

# 3. Verify health & UIs
# App Readiness: http://localhost:8080/actuator/health/readiness
# Swagger UI:    http://localhost:8080/swagger-ui.html
# Prometheus:    http://localhost:9090
# Grafana:       http://localhost:3000 (admin / admin)

# 4. Run unit tests via Maven container (or local mvn test with JDK 21)
docker run --rm -v "${PWD}:/app" -v om-m2-cache:/root/.m2 -w /app maven:3.9.9-eclipse-temurin-21 mvn -B test "-Dtest=*Test,*Tests,!ProductControllerIntegrationTest,!InventoryConcurrencyIntegrationTest"

# 5. Stop
docker compose down
```

## 21. Known Limitations & Future Improvements

- **Outbox throughput:** Increasing `outbox.batch-size` or partitioning outbox polling across multiple app instances (`FOR UPDATE SKIP LOCKED`) will drain large backlogs faster than a single 200ms sequential poller.
- **`processed_events` / `idempotency_keys` retention:** Long-running production deployments should schedule periodic archival/cleanup of old records.
- **Testcontainers on Windows Docker-in-Docker:** `ProductControllerIntegrationTest` and `InventoryConcurrencyIntegrationTest` require either a host JDK 21 + Maven installation or an exposed Docker TCP socket (`2375`); live end-to-end verification was executed against the running Compose stack.
