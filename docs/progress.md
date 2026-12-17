# Progress

Status of this repo, newest first. CI numbers are only ever copied from CI runs, never estimated.

## 2026-12-17

**State:** CI fully green (build and tests, Terraform fmt and validate, k6 load test and reconciliation
gate). Performance numbers in the README come from
[run 49981011347](https://github.com/vaibhav-gaur15/payments-service/actions/runs/49981011347).

### Found and fixed through CI

1. **`mvnw` not executable** (exit code 126): the repo was created on Windows; the executable bit is now
   set in git (`1b10add`).
2. **Terraform formatting:** `terraform fmt` does not align an attribute whose value spans several lines
   with its neighbours. Fixed in `ecs.tf` and `messaging.tf` (`1b10add`).
3. **Test isolation:** all test classes shared one Postgres and one processor simulator, but `AwsFlowTest`
   writes history to Cassandra while the others write it to memory, so a reconciliation report counted
   rows the other class had sent elsewhere. Locally this was hidden because `AwsFlowTest` needs Docker and
   was skipped. `AwsFlowTest` now has its own database and processor (`fe5a8e4`).
4. **Load-test reporting:** k6 only exports a tagged sub-metric such as `{op:pay}` when a threshold names
   it, so per-operation latencies read 0 ms; thresholds added. The DLQ depth check now uses the right
   region and queue URL (`a5bd3e1`).
5. A README edit was briefly pushed empty (`38fb728`, a file-encoding mistake while editing); restored in
   the next commit (`daf8c0d`).

### Verified

- 22 tests locally without Docker; 23 in CI, including `AwsFlowTest` against LocalStack SNS/SQS and
  Cassandra 5.
- Load test: 12,839 requests at 105/s, 0% failed; 865 retried keys, 0 mismatches; reconciliation exact
  against the processor and the Cassandra history.

### Not verified

- The Terraform has been formatted and validated, never applied (needs an AWS account and costs money).
- The `aws` profile (Keyspaces over TLS with SigV4) is not exercised in CI.

### Still to do

- Add a payments-service card to the portfolio site.
