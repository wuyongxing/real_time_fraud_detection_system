# Test Results

Verification date: 2026-12-15.

## Environment

| Component | Version / notes |
|---|---|
| Host | macOS 27.0.1, arm64 |
| Java | JetBrains Runtime 25.0.4.1 for local test execution; source and bytecode target Java 21 via Maven release 21. CI is configured for Temurin 21. |
| Maven | 3.9.11 |
| Python | 3.14.7 |
| Moto | 5.2.7 |
| boto3 | 1.45.0 |
| Flask / flask-cors | 3.1.3 / 6.0.5 |
| Local AWS endpoint | `http://127.0.0.1:5000` |

The local integration environment implements the SQS, SNS, DynamoDB, and
CloudWatch Logs APIs used by the service. It is intentionally not a replacement
for an Amazon EKS run.

## Automated Test Summary

| Test suite | Tests | Result |
|---|---:|---|
| `fraud-domain` unit tests (Surefire) | 21 | Passed |
| `fraud-service` unit tests (Surefire) | 29 | Passed |
| `TransactionFlowIT` integration tests (Failsafe) | 3 | Passed |
| **Total** | **53** | **Passed** |

Command:

```bash
./scripts/run-integration-tests.sh
```

The integration suite verified:

- HTTP `202` acceptance and correlation ID propagation;
- SQS publication and long-poll consumption;
- amount-based fraud detection;
- clean-transaction handling without an alert;
- SNS alert delivery to a subscribed SQS queue;
- DynamoDB claim, duplicate rejection, completion, and release behavior;
- CloudWatch Logs delivery of API and worker events joined by `traceId`.

## Coverage

Generated from the final `fraud-service` and `fraud-domain` JaCoCo CSV files
after the integration run:

| Module | Line coverage | Branch coverage | Instruction coverage | Methods |
|---|---:|---:|---:|---:|
| `fraud-domain` | 83/86 (96.5%) | 38/44 (86.4%) | 409/418 (97.8%) | 14/16 (87.5%) |
| `fraud-service` | 579/666 (86.9%) | 86/138 (62.3%) | 2131/2355 (90.5%) | 111/114 (97.4%) |
| **Total** | **662/752 (88.0%)** | **124/182 (68.1%)** | **2540/2773 (91.6%)** | **125/130 (96.2%)** |

See [coverage-summary.md](coverage-summary.md) for the generated table and:

- [fraud-domain JaCoCo HTML](jacoco-domain/index.html)
- [fraud-service JaCoCo HTML](jacoco-service/index.html)

## Local End-to-End Demo

Command:

```bash
./scripts/local/demo.sh
```

Result: passed. The API accepted a clean transaction, a high-amount
transaction, and a suspicious-account transaction. The worker produced exactly
the two expected SNS alerts, and the API and worker events for each correlation
ID were present in CloudWatch Logs. The raw output is in
[local-demo.log](local-demo.log).

## Local Worker Crash/Restart Test

Command:

```bash
./scripts/resilience/local-worker-restart.sh
```

The worker process is killed with `SIGKILL` during a 100-transaction burst and
restarted. Result:

| Metric | Result |
|---|---:|
| Transactions submitted / accepted | 100 / 100 |
| Transactions processed | 100 |
| Missing transactions | 0 |
| Expected fraud alerts | 20 |
| Alerts received | 20 |
| Missing / unexpected / duplicate alerts | 0 / 0 / 0 |
| DLQ messages | 0 |
| Worker recovery time | 4.66 s |
| Result | Passed |

Raw result: [local-resilience.json](local-resilience.json).

The locally verified invariant is: a crashed worker does not lose an accepted
transaction and the idempotency claim prevents duplicate alerts in this run.
The documented at-least-once window after a successful SNS publish remains.

## Local Functional Load Baseline

Command:

```bash
LOAD_RATE=100 LOAD_TRANSACTIONS=500 LOAD_FRAUD_RATIO=0.1 \
  ./scripts/local/load-test.sh
```

Result:

| Metric | Result |
|---|---:|
| Transaction burst | 500 over approximately 5 seconds |
| Target arrival rate | 100 TPS |
| HTTP accepted / failed | 500 / 0 |
| API latency p50 / p95 / p99 | 36.4 / 70.8 / 87.0 ms |
| Processed | 500 / 500 |
| Detection latency p50 / p95 / p99 | 1407 / 1990 / 2135 ms |
| Fraud alerts | 50 expected, 50 received |
| Missing / unexpected / duplicate alerts | 0 / 0 / 0 |
| DLQ messages | 0 |
| Result | Correctness and p95 targets passed |

Raw result: [local-load.json](local-load.json).

This is a short burst against Moto with one API process and one worker process
running eight polling loops. It demonstrates the worker concurrency path and
local functional correctness. It is not the 10-minute EKS/HPA baseline from the
[test plan](../test-plan.md).

## Static Infrastructure Checks

| Check | Result |
|---|---|
| `helm lint --strict` | Passed |
| `helm template` rendering and YAML parsing | Passed; 10 Kubernetes objects rendered |
| `terraform fmt -recursive` | Passed |

The Terraform initialization/validation step depends on downloading the AWS
provider and is also run by the CI infrastructure job. The local provider
download did not finish in this environment; perform it with the commands
below or through the CI infrastructure job:

```bash
terraform -chdir=infra/terraform init -backend=false
terraform -chdir=infra/terraform validate
```

## Amazon EKS Verification

Not executed in this local environment because no AWS credentials or
configured AWS profile were available. The repository includes:

- Terraform for the VPC, EKS, ECR, SQS, SNS, DynamoDB, CloudWatch, and IRSA;
- Helm for the workloads, Service, HPA, PDB, ConfigMap, and ServiceAccounts;
- [`scripts/deploy-aws.sh`](../../scripts/deploy-aws.sh) for build, push, and
  install;
- [`scripts/resilience/eks-pod-failure.sh`](../../scripts/resilience/eks-pod-failure.sh)
  and [`scripts/resilience/eks-node-failure.sh`](../../scripts/resilience/eks-node-failure.sh).

The planned cloud verification is:

1. Apply Terraform.
2. Run `scripts/deploy-aws.sh`.
3. Run the k6 scenario at 100 TPS for 10 minutes through a port-forward.
4. Verify HPA scaling, zero DLQ messages, alert counts, and CloudWatch
   `detectionLatencyMs`.
5. Delete a worker pod and confirm replacement and continued processing.
6. Terminate a worker node with `CONFIRM_NODE_FAILURE=YES` and confirm node
   replacement and no message loss.

Record the resulting AWS identifiers, HPA measurements, CloudWatch queries, and
fault-recovery timings here when that run is available.
