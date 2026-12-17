// Payments under load, the way merchant servers call the API: each gets an OAuth token with the
// client-credentials grant, then creates payments, retries some with the same Idempotency-Key (as after a
// network timeout), refunds part of earlier payments, and reads them back over REST and GraphQL.
//
//   k6 run -e BASE_URL=http://localhost:8080 -e AUTH_URL=http://localhost:9000 loadtest/payments.js
import http from 'k6/http';
import encoding from 'k6/encoding';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const AUTH = __ENV.AUTH_URL || 'http://localhost:9000';
const RPS = Number(__ENV.TARGET_RPS || 100);
const SECRET = __ENV.DEMO_CLIENT_SECRET || 'local-dev-secret';
const MERCHANTS = ['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'];

// 409 is a correct answer for a refund larger than what is left, so it is not a failure.
http.setResponseCallback(http.expectedStatuses(200, 201, 409));

const replayMismatch = new Counter('replay_mismatch'); // a retried key that came back as a different payment
const unknownOutcomes = new Counter('unknown_outcomes'); // processor gave no answer in time; reconciler settles

export const options = {
  scenarios: {
    merchants: {
      executor: 'constant-arrival-rate',
      rate: RPS,
      timeUnit: '1s',
      duration: __ENV.DURATION || '60s',
      preAllocatedVUs: 40,
      maxVUs: 200,
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
  // The per-operation thresholds are loose on purpose: they exist so k6 exports each operation's numbers.
  thresholds: {
    http_req_failed: ['rate<0.01'],
    replay_mismatch: ['count==0'],
    'http_req_duration{op:pay}': ['p(95)<2000'],
    'http_req_duration{op:refund}': ['p(95)<2000'],
    'http_req_duration{op:get}': ['p(95)<1000'],
    'http_req_duration{op:graphql}': ['p(95)<2000'],
    'http_reqs{op:retry}': ['count>=0'],
  },
};

export function setup() {
  const tokens = {};
  for (const m of MERCHANTS) {
    const client = `merchant-${m}`;
    const r = http.post(`${AUTH}/oauth2/token`, { grant_type: 'client_credentials', scope: 'payments/write payments/read' }, {
      headers: { Authorization: `Basic ${encoding.b64encode(`${client}:${SECRET}-${m}`)}` },
    });
    check(r, { 'token issued': (x) => x.status === 200 });
    tokens[m] = r.json('access_token');
  }
  return { tokens };
}

const mine = []; // this VU's payments: { m, id, amount }

function headers(token, key) {
  const h = { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' };
  if (key) h['Idempotency-Key'] = key;
  return h;
}

function key() {
  return `k6-${__VU}-${__ITER}-${Math.random().toString(36).slice(2, 10)}`;
}

function pay(tokens) {
  const m = MERCHANTS[Math.floor(Math.random() * MERCHANTS.length)];
  const amount = 1000 + Math.floor(Math.random() * 99000); // ~1% end in 13 and are declined
  const k = key();
  const body = JSON.stringify({ amountMinor: amount, currency: 'INR' });
  const r = http.post(`${BASE}/v1/payments`, body, { headers: headers(tokens[m], k), tags: { op: 'pay' } });
  check(r, { 'payment created': (x) => x.status === 201 });
  if (r.status !== 201) return;
  const id = r.json('id');
  if (r.json('status') === 'UNKNOWN') unknownOutcomes.add(1);
  if (r.json('status') === 'SUCCEEDED') mine.push({ m, id, amount });

  if (Math.random() < 0.1) { // the client "timed out" and retries with the same key and body
    const again = http.post(`${BASE}/v1/payments`, body, { headers: headers(tokens[m], k), tags: { op: 'retry' } });
    const same = again.status === 200 && again.json('id') === id && again.headers['Idempotent-Replayed'] === 'true';
    if (!same) replayMismatch.add(1);
  }
}

function refund(tokens) {
  const p = mine[Math.floor(Math.random() * mine.length)];
  const r = http.post(`${BASE}/v1/payments/${p.id}/refunds`, JSON.stringify({ amountMinor: Math.floor(p.amount / 3) }), {
    headers: headers(tokens[p.m], key()),
    tags: { op: 'refund' },
  });
  check(r, { 'refund answered': (x) => x.status === 201 || x.status === 409 });
}

function read(tokens) {
  const p = mine[Math.floor(Math.random() * mine.length)];
  const r = http.get(`${BASE}/v1/payments/${p.id}`, { headers: headers(tokens[p.m]), tags: { op: 'get' } });
  check(r, { 'payment read': (x) => x.status === 200 && x.json('id') === p.id });
}

function summary(tokens) {
  const m = MERCHANTS[Math.floor(Math.random() * MERCHANTS.length)];
  const day = new Date().toISOString().slice(0, 10);
  const q = `{ dailySummary(day: "${day}") { paymentsSucceeded grossMinor netMinor } }`;
  const r = http.post(`${BASE}/graphql`, JSON.stringify({ query: q }), { headers: headers(tokens[m]), tags: { op: 'graphql' } });
  check(r, { 'graphql answered': (x) => x.status === 200 && !x.json('errors') });
}

export default function (data) {
  const roll = Math.random();
  if (mine.length === 0 || roll < 0.7) pay(data.tokens);
  else if (roll < 0.85) refund(data.tokens);
  else if (roll < 0.95) read(data.tokens);
  else summary(data.tokens);
}
