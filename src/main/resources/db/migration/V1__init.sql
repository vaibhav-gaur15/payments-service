-- Money is bigint minor units (paise, cents). Statuses:
--   PROCESSING  the request that created the row is talking to the processor right now
--   SUCCEEDED / FAILED  final
--   UNKNOWN     the processor gave no definite answer (timeouts, 5xx after retries); the reconciler
--               asks the processor later and settles it. This is where eventual consistency lives.

create table merchants (
    id               bigint generated always as identity primary key,
    name             text        not null,
    -- The OAuth client (Cognito app client) that acts for this merchant.
    oauth_client_id  text        not null unique,
    created_at       timestamptz not null default now()
);

create table payments (
    id               uuid        primary key,
    merchant_id      bigint      not null references merchants (id),
    idempotency_key  text        not null,
    request_hash     text        not null,
    amount_minor     bigint      not null check (amount_minor > 0),
    currency         char(3)     not null,
    status           text        not null check (status in ('PROCESSING', 'SUCCEEDED', 'FAILED', 'UNKNOWN')),
    failure_reason   text,
    -- Refunds reserve their amount here before the processor is called, so concurrent refunds can never add
    -- up to more than was charged. The check constraint is the last line of defence.
    refunded_minor   bigint      not null default 0 check (refunded_minor >= 0 and refunded_minor <= amount_minor),
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    unique (merchant_id, idempotency_key)
);
create index idx_payments_unsettled on payments (updated_at) where status in ('PROCESSING', 'UNKNOWN');
create index idx_payments_merchant_created on payments (merchant_id, created_at desc);

create table refunds (
    id               uuid        primary key,
    payment_id       uuid        not null references payments (id),
    merchant_id      bigint      not null references merchants (id),
    idempotency_key  text        not null,
    request_hash     text        not null,
    amount_minor     bigint      not null check (amount_minor > 0),
    status           text        not null check (status in ('PROCESSING', 'SUCCEEDED', 'FAILED', 'UNKNOWN')),
    failure_reason   text,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    unique (merchant_id, idempotency_key)
);
create index idx_refunds_unsettled on refunds (updated_at) where status in ('PROCESSING', 'UNKNOWN');
create index idx_refunds_payment on refunds (payment_id);

-- Transactional outbox. Written with the status change that caused it; published to SNS afterwards.
create table outbox (
    id          bigint generated always as identity primary key,
    event_id    uuid        not null unique,
    group_id    text        not null,     -- becomes the SNS/SQS FIFO MessageGroupId: per-merchant ordering
    payload     text        not null,
    created_at  timestamptz not null default now()
);
