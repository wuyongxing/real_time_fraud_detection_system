# Test Plan

## Objectives

- Prove that the rule engine is deterministic, explainable, and correct at
  boundaries.
- Prove that the API, SQS, DynamoDB, SNS, and CloudWatch Logs compose into the
  expected end-to-end behavior.
- Prove that the service can absorb a worker process failure without losing
  queued transactions or producing duplicate alerts.
- Produce measurable evidence for the low-latency requirement and the
  resilience requirement.

## Test Levels

| Level | Tooling | Scope |
|---|---|---|
| Unit | JUnit 5, AssertJ, Mockito | Domain invariants, rules, validation, controllers, queue publishing, SNS publishing, idempotency store, detection orchestration |
| Integration | JUnit 5, Spring Boot, real AWS SDK v2 clients, Moto | API to SQS, worker to SNS/CloudWatch/DynamoDB, duplicate claims, release behavior, correlation IDs |
| Simulation | `scripts/local/demo.py` | Clean, high-amount, and suspicious-account transactions |
| Load | k6 | API throughput and latency, HPA behavior, alert volume |
| Resilience | Local process-failure script and EKS fault scripts | Worker restart, pod deletion, node termination, DLQ behavior |
| Static infrastructure | `helm lint`, `helm template`, `terraform fmt`, `terraform validate` | Chart rendering, template validity, Terraform validity |

## Unit Tests

The `fraud-domain` module contains no Spring or AWS dependencies. Its tests
cover:

- transaction invariants and normalization;
- amount threshold boundary conditions, equal-to-threshold behavior, currency
  overrides, and fallback thresholds;
- suspicious-account matching with trimming and case folding;
- multiple rule hits and deterministic ordering;
- decision consistency and defensive list copying;
- invalid rule configuration.

The `fraud-service` tests cover:

- controller acceptance, validation errors, malformed JSON, queue failures,
  and unexpected errors;
- correlation ID generation, validation, and propagation;
- SQS message body and message attributes;
- SNS message serialization, routing attributes, and failures;
- DynamoDB claim, lease, token-checked completion, and release requests;
- flagged, clean, duplicate, and failed detection paths;
- alert masking and metric updates.

Commands:

```bash
./mvnw -B -ntp test
./mvnw -B -ntp verify
```

The `verify` phase runs the JaCoCo report for both modules. Reports are written
to:

- `fraud-domain/target/site/jacoco/index.html`
- `fraud-service/target/site/jacoco/index.html`

## Integration Tests

The integration suite starts the API and worker components in one Spring
context. It uses real AWS SDK v2 clients against Moto, not mocked AWS clients.

The suite verifies:

1. A valid HTTP request is accepted with the supplied correlation ID and
   published to SQS.
2. The worker receives the message, claims the transaction in DynamoDB,
   evaluates the amount rule, logs the decision, publishes the fraud alert to
   SNS, and marks the transaction `PROCESSED`.
3. A clean transaction is marked `PROCESSED` without an SNS alert.
4. A duplicate claim while the lease is active and a claim after completion
   are rejected.
5. A released claim can be claimed again.
6. CloudWatch Logs contain both the API accepted event and the worker decision
   event for the same `traceId`.

The SNS-to-SQS subscriber queue is created per test and removed afterwards.
The suite requires:

```bash
./scripts/run-integration-tests.sh
```

The script starts Moto, resets the local resources, sources `.local/env.sh`,
sets the API and worker enabled, and runs:

```bash
./mvnw -B -Pintegration verify
```

The Moto endpoint and the resources are described in
[local development](local-development.md).

## Transaction Simulation

The local demo and the k6 load scenario generate:

- clean transactions below the amount threshold;
- high-amount transactions above the threshold;
- transactions from a configured suspicious account.

The demo asserts that only the intended transactions produce alerts.

## Resilience Tests

### Local Worker Restart

The local resilience test sends a burst of transactions to the running stack,
force-stops the worker process, restarts it, and verifies:

- every submitted transaction reaches `PROCESSED`;
- the DLQ is empty;
- each fraudulent transaction produces exactly one alert;
- no clean transaction produces an alert.

The implementation and measured result are recorded in
[docs/test-results/README.md](test-results/README.md).

### EKS Pod Failure

Delete one running pod while a load generator is active:

```bash
./scripts/resilience/eks-pod-failure.sh api
./scripts/resilience/eks-pod-failure.sh worker
```

Expected result: the Deployment creates a replacement pod, the remaining
replica continues serving, and the SQS queue drains without message loss.

### EKS Node Failure

Terminating a worker node is a destructive action and is guarded by an explicit
confirmation:

```bash
CONFIRM_NODE_FAILURE=YES AWS_REGION=us-east-1 \
  ./scripts/resilience/eks-node-failure.sh
```

Run this only in a non-production cluster. Expected result: the managed node
group replaces the node, pods recover across the remaining availability zone
and the new node, and transactions queued during the disruption are processed
after recovery. The script waits for both worker capacity and a replacement
Ready node. Existing pods are not automatically rebalanced onto the replacement
node; inspect placement after recovery.

### Poison Message / DLQ

Send malformed messages to the queue or delete the idempotency table while a
fraud transaction is pending. After five receives, SQS moves the message to the
DLQ. The `DlqNotEmpty` alarm should fire. Replay is covered in the runbook.

## Performance Tests

The k6 scenario in [load/transactions.js](../load/transactions.js) uses a
constant arrival rate. The target baseline for EKS is:

- 100 transactions per second for 10 minutes;
- API p95 latency below 200 ms;
- end-to-end detection p95 below 2 seconds;
- request failure rate below 1%;
- zero DLQ messages.

Measure end-to-end latency from CloudWatch log events that carry
`detectionLatencyMs`. Record HPA replica counts and pod distribution during
the run. The local Moto environment is used for correctness and functional
load checks, not as a production throughput benchmark.

Measure API latency with k6 running inside EKS. A port-forward measurement
includes the workstation-to-cluster network path and is suitable for functional
checks only; see [load/README.md](../load/README.md) for the in-cluster Job.

### Local Functional Load Baseline

```bash
./scripts/local/load-test.sh
```

The local harness sends 300 transactions at up to 25 TPS by default. It checks
the HTTP result, processed count, alert counts, duplicate alerts, DLQ count,
CloudWatch decision logs, and reports API and detection latency percentiles.
Latency targets are reported separately from correctness because Moto's
throughput is not representative of AWS. Use `LOAD_RATE`,
`LOAD_TRANSACTIONS`, and `LOAD_FRAUD_RATIO` to tune the run.

## Test Environments

| Environment | Components | Purpose |
|---|---|---|
| Unit | In-process Java only | Fast rule and component verification |
| Integration / local E2E | Moto, two Java processes or one combined test context | Queue, alert, logging, and idempotency behavior |
| EKS | AWS EKS, SQS, SNS, DynamoDB, CloudWatch, ECR | Deployment, HPA, logs, alerts, and fault-recovery evidence |

## Exit Criteria

- All unit and integration tests pass.
- JaCoCo reports are produced for both modules.
- The local demo produces the expected alerts and correlated logs.
- The k6 scenario stays within the stated error and latency thresholds.
- The local worker-restart test verifies zero lost transactions and no
  duplicate alerts.
- Helm and Terraform static checks pass.
- EKS pod and node failure tests show recovery with no message loss. Evidence
  and any environment-specific deviations are recorded in the test results.
