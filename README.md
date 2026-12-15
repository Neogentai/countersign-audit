# countersign-audit

A REST audit service that **reliably accepts ingest/access counts** from many reporting services and answers
*who accessed a dataset, how many records, and when*, plus *ingestion totals by dataset/provider/time*.

Java 21 · Quarkus 4.0.2 · PostgreSQL 18 · Flyway · plain JDBC · SmallRye JWT · JUnit 6 + REST Assured on real
Postgres (Dev Services / Testcontainers) · Docker Compose.

> To *countersign* is to add a second signature confirming a record: every count arrives signed (JWT) and is
> confirmed exactly once.

---

## Quick start

Needs only Docker (Desktop 4.x / Engine 25+). Examples are bash (Git Bash works on Windows).

```bash
docker compose up --build -d --wait          # app on :8080, Postgres 18 with a named volume

# Demo tokens (RS256, signed with the LOCAL-ONLY key in dev-keys/; valid for 1 hour)
W=$(scripts/token.sh tenant-a svc-dataset-query "audit:write")
R=$(scripts/token.sh tenant-a auditor-1 "audit:read")

# Record an access (the example from the brief)
curl -i -X POST localhost:8080/v1/audit/events -H "Authorization: Bearer $W" -H 'Content-Type: application/json' \
  -d '{"eventId":"evt-42","kind":"ACCESS","serviceName":"dataset-query","userId":"user-b","datasetId":"dataset-a","occurredAt":"2026-10-22T14:00:00Z","recordCount":25}'
# -> 201 {"eventId":"evt-42","status":"ACCEPTED","receivedAt":"..."}   (repeat it: 200 "DUPLICATE")

# Record an ingest
curl -i -X POST localhost:8080/v1/audit/events -H "Authorization: Bearer $W" -H 'Content-Type: application/json' \
  -d '{"eventId":"evt-43","kind":"INGEST","serviceName":"ingest-gateway","userId":"svc-loader","datasetId":"dataset-a","providerId":"prov-1","occurredAt":"2026-10-22T13:00:00Z","recordCount":1000}'

# Who accessed dataset-a, how many records, when ([from, to), occurrence time)
curl -s -G localhost:8080/v1/audit/access -H "Authorization: Bearer $R" \
  --data-urlencode datasetId=dataset-a --data-urlencode from=2026-10-22T00:00:00Z --data-urlencode to=2026-10-23T00:00:00Z

# Ingestion totals by dataset/provider (offsets are fine; '+' must be URL-encoded, which --data-urlencode does)
curl -s -G localhost:8080/v1/audit/ingest-counts -H "Authorization: Bearer $R" \
  --data-urlencode from=2026-10-22T02:00:00+02:00 --data-urlencode to=2026-10-23T00:00:00Z

scripts/restart-check.sh                     # proves acknowledged events survive app AND database restarts
docker compose down -v                       # stop and delete the data volume
```

Other demo tokens: `scripts/token.sh tenant-b auditor-2 "audit:read"` (another tenant: sees nothing of tenant-a),
`scripts/token.sh tenant-a svc "audit:read audit:write"` (both scopes), `scripts/token.sh t s "audit:read" -60`
(already expired: 401). OpenAPI: `localhost:8080/q/openapi`; health: `localhost:8080/q/health`.

## Tests

```bash
./mvnw verify        # Windows: mvnw.cmd verify   (JDK 21 + Docker; Dev Services starts postgres:18)
```

**138 tests, all passing:** 53 unit tests (no framework, no DB) and 85 integration tests (`@QuarkusTest` over HTTP against a real `postgres:18` container).

| Brief asks to test | Where |
|---|---|
| Both kinds' counts | `EventAcceptanceTest` (ACCESS items + total; INGEST grouped by dataset/provider, ACCESS excluded) |
| Retries / conflicts | `EventAcceptanceTest` (identical replay 200, same instant in another offset = identical, changed data 409, dedup key includes tenant and `sub`) |
| Concurrent duplicates | `ConcurrencyTest` (24 identical racers → one 201 + 23×200, counted once; 24 conflicting racers → one winner + 23×409) |
| Tenant isolation / authentication | `AuthenticationTest` (missing, malformed, forged, `alg:none`, expired, wrong iss/aud, no tenant → 401; wrong scope → 403), `EventAcceptanceTest` (body `tenantId` and `X-Tenant-Id` header ignored) |
| Time boundaries | `QueryTest` (`from` inclusive, `to` exclusive at µs precision, `+02:00` bounds normalised to UTC, invalid windows 400) |
| Late / out-of-order events | `QueryTest` (sorted by occurrence time, late arrival appears in an already-queried window, receipt time never used) |
| Failure / restart | `FailureAndDurabilityTest` (real lock timeout → 503 + `Retry-After`, zero rows written, retry → 201 once; 2xx ⇒ already committed), `scripts/restart-check.sh` (app and Postgres restarts) |
| Units | `EventParserTest`, `AuditEventServiceTest`, `QueryParamsTest`, `WhereTest`, `StorageTest`, `TimestampsTest`, `ProblemMappersTest` (500s leak nothing) |

---

## Requirements checklist

| # | Requirement | Status |
|---|---|---|
| R1 | `POST /v1/audit/events`, one event; required fields, types, `providerId` for INGEST; invalid → 400 | ✅ |
| R2 | Bearer JWT; signature + expiry verified with a configurable key; `tenantId`/`sub`/scopes from claims; `audit:write`/`audit:read`; 401 vs 403; demo tokens | ✅ |
| R3 | Tenant only from the verified token; body fields and headers cannot override it | ✅ |
| R4 | Dedup key `(tenantId, sub, eventId)`; identical replay = successful no-op; changed data = 409; concurrent replays count once; separate accesses count again | ✅ |
| R5 | Acknowledged events survive restart; acceptance + dedup + count change atomic; transient failure → 503, no false success or partial change | ✅ |
| R6 | Occurrence time, not receipt time; late and out-of-order events | ✅ |
| R7 | `GET /v1/audit/access?datasetId&from&to` (+ `userId`, `serviceName`): items + total record count | ✅ (+ keyset pagination) |
| R8 | `GET /v1/audit/ingest-counts?from&to` (+ `datasetId`, `providerId`, `userId`, `serviceName`): totals by dataset/provider, INGEST only | ✅ |
| R9 | `[from, to)`, timezone required, normalised to UTC, `from < to`, tenant-scoped; invalid → 400 | ✅ |
| R10 | Code, tests, Dockerfile, Compose, README with run/test commands and curl | ✅ |
| R11 | Tests for every listed behaviour | ✅ (table above) |
| R12 | README notes (AWS, durability, consistency, scale, contract, retries/backpressure, time, limitations, AI) | ✅ (below) |
| R13 | Optional Terraform/CDK sketch | ✅ [`infra/terraform/`](infra/terraform/main.tf) (sketch: not applied or validated) |

### Assumptions (where the brief left room)

1. **Status codes:** first acceptance `201 {"status":"ACCEPTED"}`; identical replay `200 {"status":"DUPLICATE"}`
   with the original `receivedAt`. Producers treat any 2xx as acknowledged.
2. **"Identical"** compares normalised values: `2026-10-22T14:00:00Z` and `2026-10-22T09:00:00-05:00` are the same
   event. The dedup key spans both kinds (reusing an `eventId` with a different `kind` is a 409).
3. **Strict types:** `recordCount` must be a JSON integer (`25.5`, `25.0`, `"25"` → 400; Jackson would otherwise
   coerce them silently) of at most 2⁵³−1, the largest integer every JSON parser holds exactly (RFC 7493). Totals
   are arbitrary-precision, so they cannot overflow. Text fields are non-blank, at most 256 characters, and free of
   control characters and unpaired surrogates (Postgres rejects NUL, and the JDBC driver would silently turn a lone
   surrogate into `?`, merging distinct eventIds). Timestamps are truncated to microseconds (Postgres precision).
   `providerId` is optional on ACCESS and stored when given.
4. **Unknown body fields are ignored** (tolerant reader, so producers can add fields ahead of the service).
   A `tenantId` in the body or any header is never read.
5. **Scopes** come from the OAuth 2-style space-delimited `scope` claim; tokens must also carry `iss` and `aud`.
   A token without a non-blank `tenantId` is invalid (401).
6. **Pagination** on `/access`: `limit` (default 100, max 1000) and an opaque `nextCursor`. `totalRecordCount`
   and `eventCount` always cover the whole window, not the page.
7. **Empty or repeated query parameters** (`?userId=`, `?userId=a&userId=b`) are 400: silently treating them as
   "no filter" would widen an audit query.
8. **Future `occurredAt` is accepted** (clock skew between producers is real; see limitations).

---

## Design

```
reporting services ──POST (JWT audit:write)──►  AuditEventResource ─► AuditEventService ─► AuditEventRepository ─┐
                                                 (HTTP mapping)        (replay vs conflict)   INSERT … ON CONFLICT    │
auditors ──────────GET  (JWT audit:read)───────► AuditQueryResource ─────────────────────────► AuditQueryRepository ─┤
                                                 (validation)                                   one snapshot per read │
                                                                                            PostgreSQL: audit_event ◄┘
```

**One append-only table; counts are sums, not counters.** `audit_event` stores each accepted event with primary
key `(tenant_id, reporter_sub, event_id)`, which is exactly the dedup key from the brief. Accepting,
deduplicating and "changing a count" is therefore **one `INSERT … ON CONFLICT DO NOTHING RETURNING` statement**:
atomic by construction, no multi-statement transaction, and no hot counter row for concurrent writers to fight
over. Rows are never updated or deleted.

**Races and TOCTOU.** There is no check-then-insert anywhere. Two identical requests racing: the second
`INSERT` blocks on the first one's in-progress primary-key entry, then takes the conflict path once the first
commits (or inserts, if the first rolled back), so exactly one wins. The follow-up read of the stored row cannot
race with a change because rows are immutable. A page and its totals come from one `REPEATABLE READ` read-only
transaction, so they never disagree. There is no in-memory state to drift from the database.

**Durable acknowledgement.** The response is written only after the autocommit `INSERT` has committed
(`synchronous_commit=on`, `fsync=on`, the Postgres defaults used in Compose). `FailureAndDurabilityTest` checks a
201'd event is already visible to an independent session; `scripts/restart-check.sh` restarts the app and then
Postgres and re-queries.

**Transient failures → 503.** SQLSTATE classes `08` (connection), `40` (serialization/deadlock), `53`
(resources), `57` (statement timeout, admin shutdown), `55P03` (lock timeout) and pool-acquisition timeouts map to
`503` + `Retry-After: 2` with a problem body. Almost always nothing was committed. The one ambiguous case is a
connection lost *during* commit: the row may exist, and the producer's retry is then answered `200 DUPLICATE`.
Either way, retrying the same request is safe and the event is recorded at most once.

**Indexes.** Two partial covering B-trees, one per query, both leading with `tenant_id`:
`(tenant_id, dataset_id, occurred_at, reporter_sub, event_id) INCLUDE (user_id, service_name, record_count) WHERE kind='ACCESS'`
and `(tenant_id, occurred_at) INCLUDE (dataset_id, provider_id, user_id, service_name, record_count) WHERE kind='INGEST'`.
Each insert maintains the PK plus one partial index. Optional filters are appended as real predicates (not
`? IS NULL OR col = ?`) so the planner sees each query shape. There is deliberately no global sequence: the
pagination tiebreaker is the tenant's own `(reporter_sub, event_id)`, so a cursor reveals nothing about other
tenants' write volume.

**Why plain JDBC, not Hibernate:** the write is one statement with `ON CONFLICT … RETURNING` and the reads are
two aggregates; an ORM would add mapping without removing any SQL. **Why a small pool (10, default 50):** Postgres
connections are processes; replicas × pool must fit `max_connections`, and a short acquisition timeout (2 s)
turns overload into fast 503s instead of an unbounded queue.

**Errors** are RFC 9457 `application/problem+json` from one mapper class, with every invalid field listed:
`{"status":400,"detail":"Invalid audit event","errors":[{"field":"recordCount","message":"must be a JSON integer"}]}`.
401/403 come from SmallRye JWT and `@RolesAllowed`. Internal messages never leave the service.

---

## Notes the brief asked for

### Query freshness and consistency
Acceptance and query visibility **do not differ** here: both use the primary, and a 2xx is sent only after
commit, so a reader who queries after the acknowledgement sees the event (read-your-writes). Each response is a
consistent snapshot: items and totals agree. Across *pages*, each request takes a fresh snapshot, so totals can
grow between pages if late events arrive; keyset pagination on `(occurred_at, reporter_sub, event_id)` never repeats or skips rows that
existed when the first page was read. If reads move to replicas (below), visibility becomes *bounded-stale*
(Aurora replica lag is typically well under a second) and I would return an `asOf` watermark.

### Producer retries, backpressure and the 24-hour window
Contract for reporting services:
1. Persist the event locally (transactional outbox) **before** calling the service; the `eventId` is minted once
   per logical event (UUIDv7, or a deterministic id from the operation id + dataset) and reused on every retry.
2. Retry `503`, `429`, timeouts and connection errors with exponential backoff and full jitter (start ~500 ms,
   cap ~5 min), honouring `Retry-After`, for up to **24 hours from the first attempt**; then dead-letter and alert.
3. Never retry `400/401/403` (fix and alert). A `409` means the producer reused an `eventId` for different data:
   a producer bug; dead-letter it.
4. Retries are safe because dedup rows are kept for the whole retention period, far longer than 24 h, so any replay
   inside the window is answered `200 DUPLICATE`. Events delivered late still land at their occurrence time.

Server-side backpressure: a bounded pool with a 2 s acquisition timeout, `lock_timeout` and `statement_timeout`
turn saturation into quick 503s with `Retry-After`, never into a growing queue or a lost acknowledgement.
In production I would add per-tenant/per-`sub` rate limits (429) at the edge.

### Concurrency and scalability trade-offs
- **Throughput:** one indexed `INSERT` per event, no locks beyond the PK entry. A single Aurora/RDS writer handles
  thousands of these per second; the first scaling steps are a batch endpoint (many events per round trip) and
  more app replicas behind RDS Proxy. Beyond one writer, put **Kafka (MSK)** in front: the API appends to a topic
  (`acks=all`) and idempotent consumers write batches with the same `ON CONFLICT` rule. The cost is that
  acknowledgement and query visibility then differ by consumer lag, which must be documented and monitored.
- **Query load:** both queries are index-only range scans on tenant-leading partial covering indexes. Very wide
  windows over hot datasets scan many rows; the next step is hourly rollup tables (per tenant, dataset, provider,
  user, service) maintained by the writer path, combining rollups for whole hours with raw rows at the window
  edges. Read replicas absorb auditor traffic once bounded staleness is acceptable.
- **Retention:** range-partition by `occurred_at` (monthly) so expiry is `DROP PARTITION`, not `DELETE` + vacuum.
  Postgres requires the partition key in every unique constraint, which would break the global dedup key, so the
  dedup key would move to a small `(tenant_id, reporter_sub, event_id)` table partitioned by `received_at`, kept for
  at least the retry window. Expired partitions are archived to S3 (Parquet) for Athena and legal hold.
- **Multi-tenancy:** every index leads with `tenant_id`, and the tenant comes only from the token. Next steps:
  row-level security as defence in depth, and hash sub-partitioning if one tenant dominates.

### Acknowledged-event durability and recovery
A 2xx means "committed to the primary's WAL with fsync". On AWS, Aurora PostgreSQL writes each commit to a quorum
of 4 of 6 copies across 3 AZs before acknowledging, so an acknowledged event survives the loss of an instance or an
AZ. Recovery: Aurora failover (typically under a minute; producers see 503s or timeouts and retry with the same
`eventId`), point-in-time restore from continuous backups, and Aurora Global Database or cross-region snapshots
for regional DR. Flyway migrations are forward-only and run once per release (Job, not per replica).

### AWS services per component (enterprise deployment)
Sketched as Terraform in [`infra/terraform/main.tf`](infra/terraform/main.tf) (VPC, EKS, ECR, Aurora + RDS Proxy, KMS, WORM S3 archive, WAF).

| Component | Service | Why |
|---|---|---|
| API runtime | **EKS** (multi-AZ node groups, HPA), images in **ECR** with scanning | Matches the existing Kubernetes/Quarkus platform; stateless replicas scale out |
| Edge | **ALB** via AWS Load Balancer Controller, **WAF**, ACM TLS | TLS termination, request limits, per-client throttling |
| Identity | Existing IdP (e.g. Keycloak) or **Cognito** client-credentials for services; service verifies against the **JWKS** URL | No shared secrets; keys rotate without redeploying |
| Event store | **Aurora PostgreSQL** (Multi-AZ) + **RDS Proxy** | Quorum durability, fast failover, PITR; the proxy multiplexes connections from many pods |
| Buffer (high volume) | **MSK** (Kafka) | Absorbs bursts and decouples producers from DB maintenance; Bluestaq already runs Kafka |
| Archive / analytics | **S3** (Object Lock for WORM audit retention) + **Athena** | Cheap long-term retention; tamper-evident |
| Secrets / keys | **Secrets Manager**, **KMS** (encryption at rest), EKS Pod Identity / IRSA | No credentials in images or env files |
| Observability | **CloudWatch** / Managed Prometheus + Grafana, **X-Ray** / OpenTelemetry | 503 rate, p99 latency, pool saturation, replica lag |
| Regulated workloads | **AWS GovCloud (US)** | For IL-level or ITAR data |

### Coordinating the shared audit contract across reporting teams
- One **versioned schema** (OpenAPI + JSON Schema for the event) in a shared repository, published as a small
  client library, with written semantics: what an ACCESS counts (records returned in one response/page), one event
  per dataset for multi-dataset operations, and how `eventId` must be generated and reused.
- **Additive-only changes within v1** (the service ignores unknown fields); breaking changes go to `/v2` with an
  overlap window and a published deprecation date.
- **Contract tests** in each producer's CI against the schema (or Pact), plus a sandbox tenant and a conformance
  script (replay, 409, 503 handling) that every new reporting service must pass before getting `audit:write`.
- An owning team, an RFC process for changes, and dashboards per `sub` (409s, 400s, retry rates) so a misbehaving
  producer is visible to its owners.

---

## Limitations and what I would do next
- No rate limiting (429), metrics endpoint or JSON logging yet; I would add Micrometer metrics for 503s and pool
  wait time first.
- Future `occurredAt` is not bounded; I would reject more than a few minutes ahead once producers' clocks are known.
- Totals are computed on demand; at large scale add hourly rollups (above).
- `dev-keys/` holds a **local-only** demo key pair so reviewers can mint tokens; it is never baked into the image
  (Compose mounts the public key). Production uses the IdP's JWKS.
- Retention/partitioning is designed above but not implemented.

## Verified by hand against the Compose stack
Run on Docker Desktop (Engine 29) from this repository:
- every curl example above: `201 ACCEPTED`, replay `200 DUPLICATE`, changed data `409`, invalid body `400` listing
  all six bad fields, expired token `401`, read token on POST `403`, `tenant-b` sees zero of `tenant-a`'s events;
- `scripts/restart-check.sh`: `PASS` (total unchanged and replay still `200` after restarting the app, then Postgres);
- `docker compose stop db` → `POST` answers `503` + `Retry-After: 2` in 17 ms; after `docker compose start db` the
  same event is accepted once and counted once;
- the app container runs as a non-root user (uid 185).

## Time spent
About **40 minutes** of the 120-minute limit, from the start of the timer to the final commit (1:22 remained).
That covers reading the brief, the build, the test iterations, an independent review and its fixes, and the
Compose, restart and clean-clone checks. JDK, Maven and the Docker base images were installed and cached before the
timer started.

## How I used AI
I used **Claude Code (Claude Opus 5.5)** in VS Code as a pair programmer, with my own Java/Quarkus and PostgreSQL
reference notes loaded as context. Every commit carries a `Co-Authored-By: Claude` trailer.

- **What the AI did:** turned the brief into the requirements checklist and assumptions, proposed the design,
  and wrote most of the code, tests, scripts and this README draft.
- **What I did:** set the constraints (DRY/SOLID without speculative abstraction, no tautological tests, an
  explicit race/TOCTOU review), chose between options where the brief was open, reviewed the code, and ran
  everything. I can explain each decision above.
- **How it was verified:** nothing was accepted on the AI's word. The 138 automated tests run over HTTP against a
  real Postgres 18 container (and in GitHub Actions on every push); the Compose stack was exercised by hand as
  listed above, including from a clean clone; and a separate AI review pass read the code cold, without the
  author's reasoning, and checked driver and pool behaviour in the actual jars.
- **Problems caught in review** (each fixed and covered by a test):
  - a mutable WHERE-clause builder that let the page cursor leak into the totals query;
  - empty query parameters (`?userId=`) silently widening an audit query to all users;
  - summed counts overflowing a Java `long` (a permanent 500 for that window), now capped per event and summed
    exactly;
  - NUL and unpaired-surrogate text: a 500, or two distinct eventIds silently stored as the same key;
  - a pagination cursor exposing a global row id, which let one tenant estimate others' volume;
  - crafted cursors reaching Postgres with out-of-range timestamps.
- **Review advice I declined:** removing the explicit reset of pooled-connection state. The pool does reset it,
  but a write running in a leftover read-only or snapshot transaction would be a correctness bug, so the code
  doesn't rely on that.
