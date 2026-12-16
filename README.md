# Real-Time Fraud Detection System

A Java service that validates financial transactions, evaluates explainable
fraud rules, publishes alerts, and runs on AWS EKS with SQS, SNS, DynamoDB, and
CloudWatch.

The project implements the supplied [project brief](docs/requirements.md) using
AWS resources. It includes a local development environment based on Moto for
fast feedback, Terraform for AWS infrastructure, Helm for Kubernetes, and
automated tests for the API, queue consumer, rule engine, alerting, and
logging.

## Architecture

```mermaid
flowchart LR
    Client[Client] -->|POST /api/v1/transactions| Service[Service: fraud-detection-api]
    Service --> API[API pods]
    API -->|SendMessage| SQS[SQS transactions]
    SQS -->|long poll| Worker[Worker pods]
    SQS -->|retry limit| DLQ[DLQ]
    Worker --> Rules[Rule engine]
    Worker -->|claim / finalize| DDB[(DynamoDB)]
    Worker -->|FRAUD_ALERT| SNS[SNS alerts]
    API -->|JSON logs| CW[(CloudWatch Logs)]
    Worker -->|JSON logs| CW
    CW --> Alarms[CloudWatch alarms]
    Alarms --> SNS
```

The API and worker are separate Deployments from the same image. The API
publishes validated transactions to SQS and returns `202 Accepted`; the worker
long-polls the queue, evaluates rules, records the processing claim, and sends
an alert when a transaction is flagged.

See [docs/architecture.md](docs/architecture.md) for runtime, AWS, sequence,
reliability, and security views, and [docs/adr/](docs/adr/) for the design
decisions.

## Repository Layout

```text
.
├── fraud-domain/                 Pure Java transaction model and rule engine
├── fraud-service/                Spring Boot API, worker, AWS adapters, tests
├── deploy/helm/fraud-detection/  Kubernetes Helm chart
├── infra/terraform/              AWS VPC, EKS, SQS, SNS, DynamoDB, IAM, ECR
├── scripts/                      Local emulator, integration, deployment, tests
├── load/                         k6 load test and verification guidance
├── docs/                         Architecture, ADRs, runbook, test results
├── Dockerfile
├── pom.xml
├── mvnw
└── requirements-dev.txt
```

## Prerequisites

Local development:

- JDK 21 (the build targets Java 21)
- Python 3.11 or newer
- Git

AWS deployment additionally requires:

- An AWS account and credentials with permission to create the Terraform
  resources
- Terraform 1.9 or newer
- AWS CLI v2
- Docker (optional; the deployment script falls back to Jib when Docker is
  unavailable)
- Helm 3
- kubectl

The Maven wrapper downloads Maven 3.9.11, so a system Maven installation is not
required.

## Quick Start with the Local AWS Emulator

The local environment uses Moto instead of a real AWS account. It provisions
SQS, SNS, DynamoDB, and CloudWatch Logs resources that match the service
configuration.

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements-dev.txt

./scripts/local/demo.sh
```

`scripts/local/demo.sh` starts Moto, resets and provisions the local
resources, builds the service, starts an API process and a worker process, and
submits three transactions:

1. a clean transaction;
2. a transaction above the amount threshold;
3. a transaction from the locally configured suspicious account.

The script verifies the expected alerts, the DynamoDB idempotency records, and
that both the API and worker log events for the same correlation IDs reached
CloudWatch Logs. Local resources remain available for inspection after the
script exits. Stop Moto with:

```bash
./scripts/local/moto-down.sh
```

The local emulator requires Maven dependencies to be downloadable. The first
build can take several minutes.

### Manual Local Run

```bash
./scripts/local-aws-up.sh
source .local/env.sh

# Terminal 1
./scripts/local/start-api.sh

# Terminal 2
./scripts/local/start-worker.sh

# Terminal 3, after both health endpoints are ready
python scripts/local/demo.py
```

The API listens on port 8080. The worker also exposes actuator endpoints on
port 8081 for local checks, even though only the API has a Kubernetes Service.

Example request:

```bash
curl -i -X POST http://localhost:8080/api/v1/transactions \
  -H 'Content-Type: application/json' \
  -H 'X-Correlation-ID: demo-trace-001' \
  -d '{
    "transactionId": "demo-2026-0001",
    "accountId": "acct-demo-001",
    "amount": 15000.00,
    "currency": "USD",
    "merchantId": "merchant-demo",
    "merchantCategory": "electronics",
    "countryCode": "US",
    "occurredAt": "2026-01-15T10:15:30Z"
  }'
```

## API

### Endpoints

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/v1/transactions` | Validate and enqueue a transaction |
| `GET` | `/actuator/health` | Liveness and readiness health groups |
| `GET` | `/actuator/health/liveness` | Kubernetes liveness probe |
| `GET` | `/actuator/health/readiness` | Kubernetes readiness probe |
| `GET` | `/actuator/prometheus` | Prometheus-format application metrics |

The API returns `202 Accepted` for a queued transaction, `400 Bad Request` for
validation errors, and `503 Service Unavailable` if the queue rejects the
message.

### Rules

| Rule ID | Configuration | Match condition |
|---|---|---|
| `AMOUNT_THRESHOLD` | `fraud.rules.amount-thresholds.<CURRENCY>` and a default threshold | Amount is strictly greater than the threshold for the transaction currency |
| `SUSPICIOUS_ACCOUNT` | `fraud.rules.suspicious-accounts` | Account ID matches the list after trimming and lowercasing |

Rules are configured in `fraud-domain` as pure Java classes and exposed through
Spring properties. In Kubernetes, the Helm chart renders them into a ConfigMap
mounted at `/etc/fraud/rules/application.yml`. Each fraud alert includes the
matching rule IDs and reasons.

### Configuration

| Environment variable | Default | Purpose |
|---|---|---|
| `API_ENABLED` | `true` | Enable the HTTP ingestion component |
| `WORKER_ENABLED` | `false` | Enable the SQS polling component |
| `AWS_REGION` | `us-east-1` | AWS region for SDK clients and logs |
| `AWS_ENDPOINT_URL` | empty | Optional endpoint override for local emulators |
| `SQS_QUEUE_URL` | empty | Transaction queue URL; required by the active role |
| `SNS_TOPIC_ARN` | empty | Fraud alert topic; required by the worker |
| `IDEMPOTENCY_TABLE_NAME` | empty | DynamoDB table; required by the worker |
| `IDEMPOTENCY_LEASE_SECONDS` | `20` | Claim lease; keep below the 30-second SQS visibility timeout |
| `IDEMPOTENCY_RETENTION_DAYS` | `7` | Completed-item TTL |
| `CLOUDWATCH_LOG_GROUP` | empty | Log group; empty disables CloudWatch shipping |
| `CLOUDWATCH_LOG_STREAM_PREFIX` | `fraud-detection` | Log stream prefix |
| `WORKER_WAIT_TIME_SECONDS` | `20` | SQS long-poll wait |
| `WORKER_MAX_MESSAGES` | `10` | Maximum SQS batch size |
| `WORKER_POLLER_THREADS` | `8` | Concurrent SQS poller loops per worker pod |
| `WORKER_SHUTDOWN_TIMEOUT_SECONDS` | `30` | Worker drain timeout |
| `DEFAULT_AMOUNT_THRESHOLD` | `10000` | Default amount threshold |
| `USD_AMOUNT_THRESHOLD` / `EUR_AMOUNT_THRESHOLD` / `GBP_AMOUNT_THRESHOLD` / `CNY_AMOUNT_THRESHOLD` | `10000` / `9000` / `8000` / `70000` | Currency-specific amount thresholds |

The suspicious-account list is bound from `fraud.rules.suspicious-accounts`.
In Kubernetes, set it through the Helm value `rules.suspiciousAccounts`.

## Tests

Run unit tests:

```bash
./mvnw -B -ntp test
```

Run unit tests and generate JaCoCo coverage reports:

```bash
./mvnw -B -ntp verify
```

Run the full integration suite against the local AWS emulator:

```bash
./scripts/run-integration-tests.sh
```

The integration suite starts the API and the worker in one Spring context,
submits transactions over HTTP, and verifies:

- queue publication and consumption;
- amount-based fraud detection;
- clean-transaction handling;
- SNS-to-SQS alert delivery;
- DynamoDB claim, duplicate, completion, and release behavior;
- CloudWatch Logs delivery and correlation between API and worker events.

See [docs/test-plan.md](docs/test-plan.md) for the complete test strategy and
[docs/test-results/README.md](docs/test-results/README.md) for measured results, coverage
reports, and performance and resilience evidence.

Run the local worker crash/restart exercise:

```bash
./scripts/resilience/local-worker-restart.sh
```

It force-stops the worker during a transaction burst, restarts it, and verifies
that every transaction is processed and every expected alert is delivered.

Run a local functional load baseline:

```bash
./scripts/local/load-test.sh
```

The defaults send 300 transactions at up to 25 TPS. Adjust `LOAD_RATE`,
`LOAD_TRANSACTIONS`, and `LOAD_FRAUD_RATIO` to tune the run. The local result
is a regression baseline, not a production throughput result.

### Verification Snapshot

Local verification completed on 2026-12-15:

- 50 unit tests and 3 integration tests passed;
- 88.0% total line coverage and 68.1% total branch coverage;
- Helm lint/template rendering, Terraform formatting, and Terraform validation
  passed;
- the local demo produced exactly the expected clean and fraud outcomes;
- a forced worker crash and restart during a 100-transaction burst produced
  zero lost transactions, zero duplicate alerts, and an empty DLQ;
- a 500-transaction local burst at up to 100 TPS passed the API p95 (70.8 ms)
  and local detection p95 (1,990 ms) targets.

AWS verification completed on 2026-12-16 in AWS Global `ap-southeast-2` on EKS
1.36 with two `c7i-flex.large` nodes:

- the smoke test accepted and processed three transactions, delivered the two
  expected fraud alerts, and produced correlated API and worker logs;
- the 10-minute in-cluster k6 run at 100 TPS returned 202 for 60,000 of 60,001
  requests, with API p95 18.79 ms; all 60,000 accepted transactions were
  processed and the DLQ stayed empty;
- deleting a worker pod during a 2,000-transaction burst lost no transactions
  and produced no duplicate alerts; terminating a worker node was recovered by
  the managed node group;
- HPA scaled API and worker replicas during the load test, while the fixed
  two-node group left some scaled pods pending.
- all Terraform-managed resources were destroyed after testing; only the EKS
  cluster KMS key remains in the AWS minimum 7-day pending-deletion window.

See [the AWS verification results](docs/test-results/README.md#amazon-eks-verification)
for the measurements, evidence links, and caveats.

## AWS Deployment

The Terraform configuration creates:

- a two-AZ VPC with private node subnets and NAT gateways;
- an EKS cluster and managed node group;
- an ECR repository;
- an SQS transaction queue and a dead-letter queue;
- an SNS fraud alert topic with optional email subscription;
- a DynamoDB processed-transaction table with TTL;
- a CloudWatch log group, fraud alert metric filter, and alarms;
- separate IRSA roles for the API and worker service accounts.

The Helm chart creates:

- API and worker Deployments and ServiceAccounts;
- an API Service;
- an HPA and a PodDisruptionBudget for each Deployment;
- the rules ConfigMap;
- health probes, resource limits, topology spread, and hardened pod security
  settings.

### 0. Configure AWS Credentials

The repository never stores AWS credentials. Use a non-root IAM user for this
exercise. For a disposable Free Tier account, attach `AdministratorAccess`
temporarily; for a shared or production account, use a narrowly scoped
deployment role instead. Do not create access keys for the root user.

1. In the AWS console, create an IAM user (for example,
   `fraud-test-deployer`) without console access.
2. Attach the policy needed for the Terraform and deployment steps.
3. Create an access key of type **Command Line Interface (CLI)**.
4. On the workstation, create a named profile. If `~/.aws` already contains
   profiles, append these sections instead of overwriting the files. Replace
   the placeholders with the access key values:

```bash
mkdir -p ~/.aws

cat > ~/.aws/credentials <<'EOF'
[fraud-test]
aws_access_key_id = YOUR_ACCESS_KEY_ID
aws_secret_access_key = YOUR_SECRET_ACCESS_KEY
EOF

cat > ~/.aws/config <<'EOF'
[profile fraud-test]
region = us-east-1
output = json
EOF

chmod 600 ~/.aws/credentials ~/.aws/config
```

5. Use the profile explicitly. The deployment scripts call AWS CLI and
   Terraform, which both honor `AWS_PROFILE`:

```bash
export AWS_PROFILE=fraud-test
aws sts get-caller-identity --profile fraud-test
```

The credentials files are outside the repository and must never be committed.
After the short-lived test, delete the access key and the temporary IAM user.

### Region selection

AWS accounts are global; `ap-southeast-2` in the console is only the currently
selected Region. Use the Region selector in the console to switch Regions;
IAM users and access keys are not regional. The SDK and Terraform use the
Region configured for the run, so keep these values consistent:

- the `region` in the AWS profile;
- `aws_region` in `infra/terraform/terraform.tfvars`;
- the Region selected for the console and `aws`/`kubectl` commands.

The examples and pricing estimates in this repository use `us-east-1`.
`ap-southeast-2` is also supported: set the profile `region` and
`aws_region` to `ap-southeast-2` before applying. Prices, available EKS
versions, and service quotas can differ by Region. This guide targets AWS
Global; AWS China is a separate account and partition with different endpoint
domains and needs additional adaptation.

### Free Tier instance eligibility

Some Free Tier accounts restrict EC2 launches to instance types that carry the
`free-tier-eligible` attribute. If the managed node group cannot launch its
configured type, list eligible types in the target Region and select an
x86_64 type:

```bash
aws ec2 describe-instance-types \
  --filters Name=free-tier-eligible,Values=true \
  --query 'InstanceTypes[].{Type:InstanceType,VCpus:VCpuInfo.DefaultVCpus,MemoryMiB:MemoryInfo.SizeInMiB,Arch:ProcessorInfo.SupportedArchitectures}'
```

The verification run used `c7i-flex.large` in `ap-southeast-2` because it is
free-tier-eligible there. Other accounts or Regions may permit a different
type; set `node_instance_type` accordingly. The chart and managed node group
currently use a Linux x86_64 image, so avoid arm64-only instance types unless
you also switch the image and AMI architecture.

### 1. Provision AWS Resources

```bash
cd infra/terraform
cp terraform.tfvars.example terraform.tfvars
# Edit terraform.tfvars: set aws_region, alert_email, and your network settings.
terraform init
terraform apply
```

Confirm the optional SNS email subscription if `alert_email` is set. Restrict
`cluster_endpoint_public_access_cidrs` before using the cluster for anything
other than a short-lived demo.

### 2. Build, Push, and Deploy

The deployment script needs Terraform outputs, so run it after `terraform
apply`:

```bash
./scripts/deploy-aws.sh
```

The script:

1. logs in to ECR;
2. builds the image for `linux/amd64` and pushes it with a git-based tag;
3. updates the kubeconfig;
4. installs `metrics-server` for HPA;
5. installs or upgrades the Helm chart with IRSA role ARNs and AWS resource
   values;
6. waits for the rollout and prints the Kubernetes resources.

If Docker is unavailable, the script uses the Jib Maven plugin to build and push
the same `linux/amd64` image. Set `BUILD_WITH_JIB=true` to force the Jib path
even when Docker is installed.

To supply additional chart values for a test run, set `HELM_VALUES_FILE` to a
values file. For example, the cloud verification can enable a suspicious
account while leaving the chart defaults unchanged.

To run Terraform apply as part of the same command:

```bash
RUN_TERRAFORM_APPLY=true ./scripts/deploy-aws.sh
```

The optional `alert_email` subscription is created by Terraform but must be
confirmed by the recipient.

### 3. Access the API

The chart exposes a `ClusterIP` Service by default. Use a port-forward for a
demo:

```bash
kubectl -n fraud-detection port-forward svc/fraud-detection-api 8080:80
```

In another terminal:

```bash
curl -i -X POST http://127.0.0.1:8080/api/v1/transactions \
  -H 'Content-Type: application/json' \
  -d '{
    "transactionId": "aws-demo-001",
    "accountId": "acct-demo-001",
    "amount": 15000.00,
    "currency": "USD",
    "merchantId": "merchant-demo",
    "merchantCategory": "electronics",
    "countryCode": "US",
    "occurredAt": "2026-01-15T10:15:30Z"
  }'
```

Production exposure should use a private ingress or internal load balancer
with authentication and network controls. The chart intentionally leaves that
choice to the deployment environment.

### 4. Inspect Logs and Alerts

The CloudWatch log group is `/fraud-detection/<environment>/app` by default. A
Logs Insights query for fraud alerts:

```sql
fields @timestamp, event, transactionId, traceId, ruleIds, accountIdMasked, amount, currency
| filter event = "FRAUD_ALERT"
| sort @timestamp desc
| limit 50
```

The Terraform module creates:

- `<project>-<environment>-fraud-alert-detected`: an alarm on the
  `FRAUD_ALERT` log metric filter;
- `<project>-<environment>-dlq-not-empty`: an alarm when the dead-letter queue
  has visible messages.

Both alarms publish to the SNS topic.

### 5. Teardown

```bash
helm uninstall fraud-detection -n fraud-detection
helm uninstall metrics-server -n kube-system
terraform -chdir=infra/terraform destroy
```

The ECR repository is configured with `force_delete` so the destroy can remove
it together with the pushed images. Review the Terraform plan before
destroying resources.

## Reliability and Operations

- SQS visibility timeout is 30 seconds; the worker uses 20-second long polling.
- Messages move to the DLQ after five receives.
- Duplicate deliveries are suppressed with a conditional DynamoDB claim that
  has a lease, a claim token, and a TTL. The 20-second claim lease is shorter
  than the 30-second visibility timeout so a crash-redelivered message becomes
  claimable again.
- Pods run with separate IRSA roles, a read-only root filesystem, no privilege
  escalation, dropped capabilities, and a RuntimeDefault seccomp profile.
- The service declares the AWS STS SDK module, so the default credentials chain
  uses the IRSA web-identity token instead of falling back to the node role.
- The worker stops polling on graceful shutdown and finishes the message it is
  processing before exiting.
- HPA scales on CPU. `metrics-server` is installed by the deployment script.
  The managed node group is fixed at its desired size and has no cluster
  autoscaler, so HPA can create pods that remain pending when nodes are full.

See [docs/runbook.md](docs/runbook.md) for alert triage, DLQ replay, log
queries, threshold changes, and failure-injection procedures.

## Documentation

- [Project brief](docs/requirements.md)
- [Architecture](docs/architecture.md)
- [Architecture decision records](docs/adr/)
- [Test plan](docs/test-plan.md)
- [Test results and evidence](docs/test-results/README.md)
- [Operations runbook](docs/runbook.md)
- [Requirements traceability](docs/requirements-traceability.md)

## Current Limitations

- The application is rule-based; it does not include a model-training or
  model-serving pipeline.
- The system is at-least-once. A crash after SNS accepts an alert but before
  the DynamoDB finalization can produce a duplicate alert; consumers should
  treat `transactionId` as the deduplication key.
- The API Service is not publicly exposed by default.
- The Terraform node group has a fixed desired size of two nodes and no cluster
  autoscaler. HPA scales pods only; during scale-out some pods remained pending.
  After node replacement, Kubernetes did not rebalance existing pods onto the
  new node. Add Cluster Autoscaler or Karpenter for capacity-aware scaling.
- The CloudWatch Logs shipper is asynchronous; buffered log events can be lost
  when a pod is abruptly terminated. Node-failure testing produced transient
  SQS redelivery failures caused by `UnknownHostException` during node
  shutdown; SQS retries handled them and the DLQ stayed empty.
- AWS verification was performed on AWS Global in `ap-southeast-2`. AWS China
  uses a separate partition and endpoint domain and was not tested. Free Plan
  accounts may require a free-tier-eligible EC2 instance type.
