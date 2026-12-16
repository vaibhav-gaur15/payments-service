# Runbook

Symptoms, how to confirm them, what to do. Metric names are as Prometheus shows them; the Grafana
dashboard "Payments" has a panel for each.

## Payments stuck in UNKNOWN or PROCESSING

**Signal:** `/internal/reconciliation` shows `unsettled > 0` for more than a minute;
`payments_processor_calls_total{outcome="TRANSIENT_ERROR"}` rising.

1. Is the processor answering? `payments_processor_calls_total` by outcome. Mostly `TRANSIENT_ERROR`:
   the processor is down or slow, and payments will settle once it is back. Nothing to do but watch.
2. Is the reconciler running? Logs `reconciler settled N`, metric `payments_settled_total{by="reconciler"}`.
   If not: is the scheduler alive on any instance (`app.reconciler.enabled`)?
3. Never settle a row by hand to `FAILED` without asking the processor first: the card may have been
   charged. If you must act by hand, use the processor's dashboard, then let the reconciler pick it up.

## Outbox growing

**Signal:** `payments_outbox_depth` keeps rising.

1. Logs: `outbox relay failed, will retry`. Usually SNS throttling, IAM (`sns:Publish` denied after a role
   change), or the topic missing.
2. Only one relay runs at a time (advisory lock). If a relay instance hangs mid-batch, its transaction holds
   the lock; `idle_in_transaction_session_timeout` (30 s) ends it and another instance takes over.
3. Events are not lost while they wait: they stay in Postgres until published.

## Dead-letter queue

**Signal:** CloudWatch alarm `<name>-history-dlq-not-empty` or `-notifications-dlq-not-empty`.

1. Read a message without deleting it:
   `aws sqs receive-message --queue-url <dlq-url> --visibility-timeout 0 --attribute-names All`
   (`ApproximateReceiveCount` 5 means the consumer failed 5 times).
2. Find why in the logs: `message <id> failed (receive #n)`.
3. Fix the cause, then move the messages back:
   `aws sqs start-message-move-task --source-arn <dlq-arn> --destination-arn <queue-arn>`.
   Consumers are idempotent, so redriving a message that partly succeeded is safe.
4. The history DLQ also shows in the reconciliation report as `history_has_every_final_event: false`.

## Reconciliation report says `ok: false`

Read `checks`:

| check false | means | first step |
|---|---|---|
| `charges_match_processor` | the processor charged something we do not have as SUCCEEDED, or the reverse | look for `UNKNOWN` rows first; if none, compare ids with the processor's settlement file |
| `refunds_match_processor` | same, for refunds | as above |
| `refund_reservations_match` | a payment's `refunded_minor` differs from its refunds | a bug: stop refunds for that payment and investigate |
| `history_has_every_final_event` | Cassandra misses or duplicates events | check the history DLQ and the consumer metrics |

## A deploy that won't go healthy

ECS rolls it back by itself (deployment circuit breaker). Logs in `/ecs/<name>/api`. Typical: a Flyway
migration failed (the app refuses to start against a half-migrated schema; fix forward with a new
migration), or the DB password secret was rotated and tasks started before it propagated (they retry).

## Load-testing locally

```bash
docker compose up -d --build --wait app
k6 run -e BASE_URL=http://localhost:8080 -e AUTH_URL=http://localhost:9000 loadtest/payments.js
curl -s localhost:8080/internal/reconciliation | jq .
```
Faults are set at runtime: `curl -XPOST localhost:8090/admin/faults -H 'content-type: application/json'
-d '{"unavailableRate":0.2}'`.
