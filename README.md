# payments-service

A payment API that stays correct when things go wrong: the client retries, the processor times out after
charging the card, two refunds race, an instance dies mid-request, a queue consumer keeps failing.
Spring Boot 4 on PostgreSQL, events through SNS/SQS FIFO into Cassandra, OAuth 2.0 client credentials, and
Terraform for ECS Fargate, RDS, Keyspaces and Cognito.

## The problem

A merchant's server calls `POST /v1/payments`, and the request times out. Did the card get charged? The
merchant retries, and the card must not be charged twice. The processor answers slowly, and we must not call
the payment failed when the money moved. A support agent and an automated job refund the same order at the
same moment, and together they must not refund more than was paid. Everything downstream (history,
notifications) must see each outcome exactly once, in order, even though the queues deliver at least once.

## How it handles each case

| failure | handling | test |
|---|---|---|
| client retries a request | `Idempotency-Key`, claimed by `insert ... on conflict do nothing`; same key returns the same answer | `PaymentTest.chargesOnce…`, `concurrentRequestsWithOneKey…` |
| same key, different body | `422`, compared by request hash | `sameKeyWithADifferentBodyIsRejected` |
| processor `503` / timeout | retry with exponential backoff and full jitter; our id is the processor's idempotency key | `transientProcessorErrorsAreRetried`, `aRetryAfterATimeoutDoesNotChargeTwice` |
| no answer after all retries | stored `UNKNOWN`; the reconciler asks the processor and settles it | `…ReconciliationSucceedsThePayment`, `…ReconciliationFailsThePayment` |
| concurrent refunds | one conditional `UPDATE` reserves the amount; no read-then-write race | `twentyConcurrentRefundsCannotRefundMoreThanWasCharged` |
| crash between DB write and publish | transactional outbox | `EventsAndReportTest` |
| events out of order | FIFO group per merchant; single relay via Postgres advisory lock | `eachMerchantsEventsArePublishedInTheOrderTheyHappened` |
| a consumer keeps failing | SQS redelivery in order, then a dead-letter queue | `AwsFlowTest` (LocalStack + Cassandra) |
| a token for another merchant, a bad scope, a forged token | JWT validation, scopes, merchant from the token only | `OAuthTest`, `scopesAreEnforced`, `aMerchantCannotSee…` |
| any of the above went subtly wrong | `/internal/reconciliation` compares our books, the processor's and the history | `ourBooksTheProcessorsAndTheHistoryAllAgree`, CI gate |

The reasoning, trade-offs and rejected alternatives are in [docs/design.md](docs/design.md). What to do
when an alarm fires is in [docs/runbook.md](docs/runbook.md).

## Architecture

```mermaid
flowchart LR
    M[Merchant server] -- "1. client_credentials" --> C[Cognito / auth role]
    M -- "2. Bearer JWT" --> ALB --> API

    subgraph ECS Fargate
        API[payments API<br/>REST + GraphQL]
        R[Reconciler]
        O[Outbox relay]
    end

    API -- "charge / refund<br/>retries + idempotency" --> PSP[Card processor]
    R -- "what happened to X?" --> PSP
    API -- "tx: status + event" --> PG[(RDS PostgreSQL)]
    R --> PG
    O -- "advisory lock,<br/>in order" --> PG
    O --> SNS{{SNS payment-events.fifo}}
    SNS --> Q1[[SQS payment-history.fifo]] --> H[History consumer] --> KS[(Keyspaces / Cassandra)]
    SNS --> Q2[[SQS merchant-notifications.fifo]] --> N[Notifier]
    Q1 -. 5 failures .-> D1[[DLQ]]
    Q2 -. 5 failures .-> D2[[DLQ]]
    API -- "GraphQL activity, summary" --> KS
```

One image runs three roles, chosen by `APP_ROLE`: the API (default), `psp` (a card-processor simulator that
returns 503s and answers late on purpose) and `auth` (a local OAuth server standing in for Cognito).

## API

```http
POST /v1/payments                      Idempotency-Key: <8-64 chars>    {"amountMinor": 12345, "currency": "INR"}
POST /v1/payments/{id}/refunds         Idempotency-Key: <8-64 chars>    {"amountMinor": 5000}
GET  /v1/payments/{id}
POST /graphql                          payment(id) { refunds }, activity(day), dailySummary(day)
```

| status | meaning |
|---|---|
| `201` | created; body has `SUCCEEDED`, `FAILED` (with reason) or `UNKNOWN` (reconciler will settle it) |
| `200` + `Idempotent-Replayed: true` | this key was used before; same answer as the first time |
| `409` | key still in flight, refund larger than what is left, or payment not refundable |
| `422` | key reused with a different body |
| `401` / `403` | no valid token / scope missing |

Amounts are integers in minor units. The simulator declines amounts ending in `13`.

## Run it

Tests (no Docker needed: embedded Postgres 17 and the simulator in the JVM; `AwsFlowTest` is skipped
without Docker):

```bash
./mvnw verify
```

Everything locally (Postgres, Cassandra, LocalStack, auth, processor, API, Prometheus, Grafana):

```bash
docker compose up -d --build --wait app
TOKEN=$(curl -s -u merchant-a:local-dev-secret-a -d grant_type=client_credentials \
  -d scope="payments/write payments/read" localhost:9000/oauth2/token | jq -r .access_token)
curl -s localhost:8080/v1/payments -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: order-000001" \
  -H 'Content-Type: application/json' -d '{"amountMinor": 49900, "currency": "INR"}' | jq .
curl -s localhost:8080/internal/reconciliation | jq .
```

GraphiQL at <http://localhost:8080/graphiql>, Grafana at <http://localhost:3000> (dashboard "Payments").
The demo client secrets are for local use only.

Load test: `k6 run -e BASE_URL=http://localhost:8080 -e AUTH_URL=http://localhost:9000 loadtest/payments.js`

AWS: `cd infra && terraform init && terraform apply -var image=... -var certificate_arn=...`. Read the
deployment section of the design notes first: this Terraform is validated in CI but has not been applied.

## Performance

Measured in CI ([run 49981011347](https://github.com/vaibhav-gaur15/payments-service/actions/runs/49981011347),
commit `a5bd3e1`), on a shared GitHub runner, API container limited to 2 CPUs / 1 GB, everything else
(Postgres, Cassandra, LocalStack, processor, auth) on the same machine. k6, 120 s at a constant 100
iterations/s across 8 merchants: 70% new payments (10% of them retried with the same key), 15% refunds,
10% reads, 5% GraphQL summaries. The processor simulator injects faults throughout: 5% of calls get a 503,
2% answer after 3 s (past our 1 s read timeout).

| | |
|---|---|
| requests | 12,839 (105/s), 0% failed |
| `POST /v1/payments` p50 / p95 / p99 | 29 ms / 208 ms / 1,144 ms |
| refund p95 · GraphQL summary p95 | 208 ms · 59 ms |
| retried Idempotency-Keys | 865, every one answered with the original payment (0 mismatches) |
| processor calls retried | 589 charges, 147 refunds (554 injected 503s, 182 late answers) |
| charged twice | 0: the processor saw 182 duplicate requests and charged none of them twice |
| reconciliation after the run | exact: 8,268 charges (₹42,01,912.10) and 1,776 refunds match the processor; 10,123 history rows in Cassandra for 10,123 final outcomes; settled within 15 s |
| dead-letter queues | empty; 36 failed webhook deliveries were redelivered by SQS and succeeded |

The p99 is the injected slow answers: a request that hits one waits out the 1 s timeout and retries. The
p50 is the processor simulator's 20 ms latency plus our two short transactions.

## Trade-offs worth knowing

* The idempotency row is committed before the processor call, not in one transaction with it. That keeps
  transactions short and needs the reconciler for crashes; see design notes §1.
* `UNKNOWN` is returned to the client as is. Hiding it behind a long synchronous wait would make p99 latency
  the processor's worst case.
* The history in Cassandra is eventually consistent; Postgres-backed reads are not. The report measures the
  gap.
* LocalStack stands in for SNS/SQS and Apache Cassandra for Keyspaces in tests. The APIs match; quotas,
  IAM and Keyspaces' restrictions do not, so the AWS profile (`application-aws.yml`) is not exercised in CI.

## Layout

```
src/main/java/com/vaibhavgaur/
  payments/  payment, refund, processor (client, retries), events (outbox, relay), aws (SNS, SQS),
             history (Cassandra), graphql, recon (reconciler), ops (report), security, merchant
  psp/       card processor simulator          authserver/  local OAuth server
src/main/resources/db/migration                Flyway schema
infra/                                         Terraform (ECS, ALB, RDS, SNS/SQS, Keyspaces, Cognito, IAM)
loadtest/payments.js                           k6
docs/                                          design notes, runbook
```
