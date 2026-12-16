# Test Results

Verification dates: 2026-12-15 (local Moto) and 2026-12-16 (AWS EKS).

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

### AWS verification environment

| Component | Value |
|---|---|
| Cloud | AWS Global, `ap-southeast-2` |
| EKS | `fraud-detection-dev`, Kubernetes 1.36.7-eks-ea69a9e |
| Nodes | 2 x `c7i-flex.large` (x86_64), across two Availability Zones |
| Network | Two NAT gateways, private node subnets |
| Image | Jib 3.5.4 image, tag `aws-e2e-20261216b` |
| Tooling | Terraform 1.10.5, Helm 3.17.3, kubectl 1.37.4, AWS CLI 1.46.3, k6 2.4.0 |
| AWS services | EKS, ECR, SQS, SNS, DynamoDB, CloudWatch Logs, IAM/IRSA |

The supplied account was a Free Plan account restricted to
free-tier-eligible EC2 instance types; `c7i-flex.large` was used for the node
group. Its service control policy denied the required services in `us-east-1`,
so the verification ran in `ap-southeast-2`.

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

The local suite was rerun on 2026-12-16 after adding the AWS STS SDK module and
the Jib build path; all 53 tests passed.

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
| `terraform init -backend=false` | Passed |
| `terraform validate` | Passed against AWS provider `5.100.0` |

The Terraform validation command:

```bash
terraform -chdir=infra/terraform init -backend=false
terraform -chdir=infra/terraform validate
```

Local validation output: [terraform-validate.txt](terraform-validate.txt).

## Amazon EKS Verification

Verified on 2026-12-16 against AWS Global `ap-southeast-2`. Terraform created
the VPC, EKS, ECR, SQS, SNS, DynamoDB, CloudWatch, IAM, and IRSA resources,
and the Helm release deployed two API and two worker replicas. The image was
built locally with Jib; no Docker daemon was required. The test used a Helm
values override with `rules.suspiciousAccounts: [acct-suspicious-001]`.

Machine-readable summary: [aws-cloud-summary.json](aws-cloud-summary.json).

The first image did not declare the AWS STS SDK module, so the default SDK
credential chain fell back to the node instance role and CloudWatch Logs
startup was denied. Adding `software.amazon.awssdk:sts` fixed the IRSA path;
the final image used the API and worker service-account roles. This is the
committed dependency change in `fraud-service/pom.xml`.

### Smoke test

The API was reached through `kubectl port-forward`; a temporary SQS queue
subscribed to the SNS topic captured alerts, and the test deleted the queue
afterward. The [local demo harness](../../scripts/local/demo.py) was reused
with the real AWS resource names.

| Check | Result |
|---|---|
| Transactions submitted / accepted / processed | 3 / 3 / 3 |
| Clean transaction | Not flagged; no alert |
| High-amount transaction | `AMOUNT_THRESHOLD` alert |
| Suspicious-account transaction | `SUSPICIOUS_ACCOUNT` alert |
| SNS alerts received | 2 expected, 2 received |
| CloudWatch API/worker trace events | Present for all three trace IDs |
| DLQ messages | 0 |

Log: [aws-demo.log](aws-demo.log).

### Deterministic 500-transaction correctness check

This run used the load harness through a port-forward and a temporary SQS
alert subscriber. It checks exact transaction IDs, not only aggregate counts.

| Metric | Result |
|---|---:|
| HTTP accepted / failed | 500 / 0 |
| Processed in DynamoDB | 500 / 500 |
| Expected / received fraud alerts | 50 / 50 |
| Missing / unexpected / duplicate alerts | 0 / 0 / 0 |
| Detection latency p50 / p95 / p99 | 52 / 144 / 315 ms |
| DLQ messages | 0 |
| API latency p95 through the port-forward | 1,937 ms |

The port-forward API number includes the network path from the workstation to
EKS and is not the API SLO measurement. The in-cluster k6 run below is the
authoritative API latency measurement. Raw result:
[aws-load-correctness.json](aws-load-correctness.json) and harness output
[aws-load-correctness.log](aws-load-correctness.log).

An initial harness run counted an SNS notification without a `transactionId`
as an unexpected alert. The test harness now ignores SNS messages without an
alert transaction ID; the rerun above passed. The initial result is retained as
[aws-load-correctness-first-attempt.json](aws-load-correctness-first-attempt.json).

### 10-minute load test at 100 TPS

k6 ran inside the cluster through
[`load/eks-k6-job.yaml`](../../load/eks-k6-job.yaml), pointing at the API
Service. The Job used `RUN_PREFIX=aws-k6`.

| Metric | Result |
|---|---:|
| Scenario | 100 TPS for 10 minutes |
| HTTP requests / 202 checks succeeded | 60,001 / 60,000 |
| Failed request rate | 1 / 60,001 (0.0017%) |
| API latency p90 / p95 / max | 14.19 / 18.79 / 1,250 ms |
| Transactions accepted / processed | 60,000 / 60,000 |
| Processed rows for `aws-k6-` in DynamoDB | 60,601 (60,000 load + 601 30s smoke) |
| Fraud alerts logged | 5,892 |
| Detection latency p95 / p99 | approximately 62 / 88 ms |
| DLQ messages | 0 |
| HPA peak desired replicas (API / worker) | 8 / 7 |
| HPA peak running replicas (API / worker) | 6 / 4 with 2 / 3 pending |
| HPA after cooldown | 2 / 2 |

The HPA increased both Deployments under load and later returned to the
two-replica minimum. Because the managed node group has no autoscaler and its
desired size is two, some HPA pods remained pending at peak. The accepted
transactions were still processed successfully.

CloudWatch Logs Insights showed 60,000 decision events in the event-breakdown
query, but counts from separate queries made while ingestion was still
settling differed by a few hundred events; the exact processed count is taken
from DynamoDB. The 60,601 `aws-k6-` rows include 601 transactions from the
30-second k6 smoke run.

Evidence:

- [aws-k6-load.log](aws-k6-load.log)
- [aws-k6-hpa-monitor.log](aws-k6-hpa-monitor.log)
- [aws-k6-load-events.json](aws-k6-load-events.json)
- [aws-k6-load-accepted.json](aws-k6-load-accepted.json)
- [aws-k6-load-latency.json](aws-k6-load-latency.json)
- [aws-k6-load-errors.json](aws-k6-load-errors.json)
- [aws-ddb-counts.json](aws-ddb-counts.json)

### Worker pod failure

A worker pod was deleted while a 2,000-transaction correctness run was in
progress. The API path stayed reachable through the port-forward; the
remaining worker processed messages while the Deployment rolled out a
replacement.

| Metric | Result |
|---|---:|
| HTTP accepted / failed | 2,000 / 0 |
| Processed in DynamoDB | 2,000 / 2,000 |
| Expected / received fraud alerts | 200 / 200 |
| Missing / unexpected / duplicate alerts | 0 / 0 / 0 |
| Detection latency p50 / p95 / p99 | 42 / 102 / 163 ms |
| DLQ messages | 0 |
| Worker rollout | Replacement pod Running; rollout completed |

Evidence:

- [aws-pod-resilience.json](aws-pod-resilience.json)
- [aws-pod-resilience.log](aws-pod-resilience.log)
- [aws-pod-failure-script.log](aws-pod-failure-script.log)

### Worker node failure

The node failure exercise terminated the EC2 node that hosted a worker pod.
The first run ran during an in-cluster k6 burst at 20 TPS for two minutes:

| Metric | Result |
|---|---:|
| HTTP requests / 202 responses | 2,401 / 2,398 |
| Failed requests | 3 (0.12%) |
| Accepted transactions processed | 2,398 |
| API latency p95 | 17.49 ms |
| DLQ messages | 0 |
| Node aftermath | Old node terminated; replacement node Ready |

The node shutdown produced seven `MESSAGE_PROCESSING_FAILED` events with
`UnknownHostException` while duplicate SQS deliveries were retried during
network loss. Each affected transaction ID had already logged
`TRANSACTION_PROCESSED` or `FRAUD_ALERT`; the queue drained and the DLQ
remained empty. Evidence:
[aws-node-failure-load-k6.log](aws-node-failure-load-k6.log),
[aws-node-failure-load-script.log](aws-node-failure-load-script.log),
[aws-node-failure-transient-failures.json](aws-node-failure-transient-failures.json),
[aws-node-failure-transient-stack.json](aws-node-failure-transient-stack.json),
[aws-node-failure-retry-outcomes.json](aws-node-failure-retry-outcomes.json).

The node-failure script was then hardened to wait for a replacement Ready node
in addition to two running worker pods. A second termination confirmed the new
wait path: the old node was removed and a replacement node became Ready after
140 seconds, with two Ready nodes and two worker pods. This second run had no
load traffic. See [aws-node-failure-script.log](aws-node-failure-script.log).

After node replacement, Kubernetes placed the replacement pods on the
surviving node; it did not automatically rebalance existing pods onto the new
node. This is a node-capacity and scheduling limitation, not a message-loss
failure.

### Teardown

Terraform destroy completed successfully with **76 resources destroyed** and
no remaining resources in Terraform state. The temporary SQS subscriber queues
and SNS subscriptions were deleted before the final destroy.

Post-destroy API checks found no EKS clusters, ECR repositories, SQS queues,
SNS topics, DynamoDB tables, CloudWatch log groups or alarms, Auto Scaling
groups, launch templates, project IAM roles, OIDC providers, EBS volumes, load
balancers, or Elastic IPs from the test. Four EC2 instances had reached the
terminated state and both NAT gateways were deleted; the only remaining VPC was
the pre-existing default VPC.

The EKS cluster KMS key remains in `PendingDeletion` for the AWS minimum
pending window of 7 days, until 2026-12-23T05:23:07Z. The Terraform module
defaulted to 30 days, so the key was rescheduled to 7 days during cleanup and
the repository configuration now sets the 7-day window. The temporary
`fraud-test-deployer` IAM user and its access key are outside Terraform and
should be deleted by the account owner after testing.

Raw verification: [aws-cleanup.json](aws-cleanup.json).
