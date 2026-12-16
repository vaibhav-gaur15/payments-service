# Design notes

What the service guarantees, how, and what it costs. Each section names the code that implements it.

## 1. Money moves at most once per Idempotency-Key

A merchant's server retries when a request times out, and it cannot tell "the payment failed" from "the
answer got lost". So every write takes an `Idempotency-Key`, and the pair (merchant, key) identifies the
operation forever.

* **Claiming the key** is one statement: `insert ... on conflict (merchant_id, idempotency_key) do nothing`
  (`PaymentRepository.insertIfAbsent`). With two concurrent requests for one key, the second insert waits on
  the unique index until the first commits, then inserts nothing. No `select`-then-`insert` gap exists, so
  no race window either.
* **The loser of the race** reads the row: a different body (compared by SHA-256 of the canonical request)
  is a client bug, answered `422`. A row still `PROCESSING` means the first request is talking to the
  processor, answered `409`; the client retries shortly. Any other state is replayed: `200`, the same body,
  `Idempotent-Replayed: true`.
* **The processor call** uses our payment id as the processor's own idempotency key, so a retry after a
  timeout cannot charge the card twice (`ProcessorClient`). Test: `aRetryAfterATimeoutDoesNotChargeTwice`.

Trade-off: the key row is committed before the processor is called, so a crash between the two leaves a
`PROCESSING` row. The reconciler handles it (section 4); the alternative, holding a transaction open across
a network call, would pin a connection and row locks for up to the processor's timeout.

## 2. Refunds cannot exceed the charge, however many arrive at once

The check and the change are one statement (`PaymentRepository.reserveRefund`):

```sql
update payments set refunded_minor = refunded_minor + :amt
where id = :id and merchant_id = :m and status = 'SUCCEEDED' and refunded_minor + :amt <= amount_minor
```

Postgres takes the row lock, re-evaluates the `where` clause on the latest row version, and updates or
matches nothing. Twenty concurrent refunds of 1,000 against a 10,000 payment: exactly ten succeed
(`RefundTest.twentyConcurrentRefundsCannotRefundMoreThanWasCharged`). A read-modify-write in Java would
pass the check twenty times. A `check (refunded_minor <= amount_minor)` constraint backs it up.

The amount is **reserved before** the processor is called and released if the refund fails, so a refund
in flight (or `UNKNOWN`) still counts against the balance. A failed refund settles in the same transaction
that gives the reservation back (`Settlement.settleRefund`).

Why not `select ... for update`? It works too, but needs a transaction around read, check and write; the
conditional update is one round trip and holds the lock for microseconds.

## 3. Retries: only what is safe, with backoff and jitter

`ProcessorClient` retries timeouts, connection failures and `5xx`, up to 3 attempts, waiting
`random(0, min(1 s, 100 ms * 2^attempt))` between them (`RetryPolicy`, "full jitter"). Full jitter spreads
the retries of many requests that failed at the same moment, so they don't hit a recovering processor in
one synchronized wave. A decline, or any other `4xx`, is an answer and is never retried.

When every attempt fails, the outcome is genuinely unknown, so the payment is stored `UNKNOWN` and the client
gets `201` with that status. Calling it `FAILED` would be a lie half the time (the card may have been charged).

## 4. Reconciliation: the processor is the source of truth for unknown outcomes

`Reconciler` runs every 2 s on every instance. It picks up `UNKNOWN` rows and `PROCESSING` rows older than
30 s (an instance died mid-request), and asks the processor by id:

| processor says | we do |
|---|---|
| the charge exists | settle to its status, e.g. the "timed out" charge was in fact SUCCEEDED |
| 404, never received | FAILED, `not_received_by_processor`: no money moved |
| still no answer | leave it, try next round |

Settling is guarded by status (`where status in ('PROCESSING','UNKNOWN')`), so the request thread and any
number of reconcilers can race and exactly one wins; the event is written once.

A second, coarser check is `/internal/reconciliation`. It compares three independent views of the money and
must show exact agreement once everything has settled:

* ours vs the processor: count and sum of successful charges, and of refunds;
* every payment's `refunded_minor` vs the sum of its non-failed refunds;
* the number of final outcomes in Postgres vs the rows in the Cassandra history.

CI runs it after the load test and fails the build on any mismatch.

## 5. Events: transactional outbox, FIFO per merchant, consumers that tolerate duplicates

The status change and its event are written in **one Postgres transaction** (`Settlement` + `Outbox`), so an
event exists if and only if the change committed. Publishing directly to SNS after the commit would lose
events on a crash; publishing before it would announce changes that may roll back.

`OutboxRelay` publishes rows to SNS in id order and deletes them. Order matters, so only one relay runs at a
time across all instances: it must hold a Postgres advisory lock (`pg_try_advisory_xact_lock`) for the
batch; the others skip the round. If a publish fails, the batch rolls back and the same rows go again next
round in the same order; SNS FIFO drops the ones it already accepted (deduplication id = event id, 5-minute
window).

```
payments ──(tx)──► outbox ──relay──► SNS payment-events.fifo ─┬─► SQS payment-history.fifo ──► Cassandra
                                     group = merchant          └─► SQS merchant-notifications.fifo ──► webhooks
```

* **Ordering:** the message group is the merchant, so one merchant's events arrive in order and different
  merchants proceed in parallel (`fifo_throughput_limit = perMessageGroupId`).
* **Failure in a consumer** (`SqsPoller`): the message is not deleted, and neither are later messages of the
  same group in that batch. SQS redelivers them after the visibility timeout, in order; FIFO keeps the
  group's later messages back meanwhile. After 5 receives a message goes to the dead-letter queue and the
  group moves on (`AwsFlowTest` forces this).
* **Duplicates:** FIFO deduplicates within 5 minutes, not forever, so consumers are idempotent: the history
  write is an upsert keyed by event id.

**Eventual consistency, stated plainly:** the REST API reads Postgres and is immediately consistent. The
history in Cassandra trails by however long the queue takes, typically well under a second. GraphQL's
`activity` and `dailySummary` read the history; `payment(id)` reads Postgres.

## 6. Two databases, each for what it is good at

| | PostgreSQL (RDS) | Cassandra (Amazon Keyspaces) |
|---|---|---|
| holds | payments, refunds, outbox, merchants | per-merchant, per-day event history |
| needs | transactions, unique constraints, conditional updates | huge append-only volume, one query pattern |
| query | by id, by key, unsettled rows (partial index) | "merchant X, day D, newest first" |

The Cassandra table is designed from its one query: partition `(merchant_id, day)` bounds a partition to a
merchant's day and spreads merchants across nodes; clustering `occurred_at desc` serves "newest first" in
storage order. No secondary indexes, no lightweight transactions, no counters: all are expensive or limited
in Keyspaces. Writes use `LOCAL_QUORUM`, which Keyspaces requires.

## 7. Authentication: OAuth 2.0 client credentials, JWT access tokens

Merchants' servers, not people, call this API. Each integration is an OAuth client that gets a 15-minute JWT
with the client-credentials grant: from Cognito in AWS (`infra/cognito.tf`), from Spring Authorization
Server locally (`authserver`). The API is a stateless resource server: it validates signature (JWKS),
issuer and expiry, maps scopes to permissions (`payments/write` for POST, `payments/read` for GET and
GraphQL), and derives the merchant from the client id in the token (`MerchantDirectory`). No request can
name a merchant, so no request can act for another one. Another merchant's payment is `404`, not `403`,
so its existence is not disclosed. `OAuthTest` runs the real token flow over HTTP, tampered token included.

## 8. Deployment (Terraform, `infra/`)

ECS Fargate behind an ALB in private subnets, two AZs. RDS Postgres 17 Multi-AZ with the master password
generated and stored by RDS in Secrets Manager, injected into the task by ECS (never in state or code).
Task role with exactly: publish to one topic, consume two queues, read/write one Keyspaces table.
Autoscaling on CPU and requests per task, slower in than out. Deployment circuit breaker rolls back a
release whose tasks never turn healthy. The ALB routes only `/v1/*` and `/graphql`; `/internal/*` is not
reachable from the internet. DLQ alarms in CloudWatch.

The Terraform is formatted and validated in CI. It has **not** been applied: that needs an AWS account and
costs money. Things a first apply would surface that `validate` cannot: service quotas, the Cognito domain
name being taken, the ACM certificate.

## Known limits

* One NAT gateway (cost); production wants one per AZ.
* `dailySummary` reads up to 10,000 events of the day; a busier merchant needs totals maintained as events
  arrive.
* Notifications are simulated: a real webhook sender needs signing, per-merchant endpoints and backoff.
* The processor simulator keeps state in memory; restarting it forgets every charge, and the reconciler
  would then fail anything unsettled as "not received".
