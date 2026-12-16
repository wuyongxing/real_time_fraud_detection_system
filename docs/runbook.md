# Operations Runbook

## Prerequisites

Run the commands in this runbook from the repository root.

### Local development and tests

- JDK 21 (the project targets Java 21)
- Python 3.11 or newer
- Git
- The Maven wrapper (`./mvnw`); a system Maven installation is not required
- The Python packages in `requirements-dev.txt` (`moto`, `boto3`, Flask, and
  Flask-CORS), installed in a virtual environment

Install the tools with the official installers or the operating-system examples
below. The commands are examples; use the package mirror or installer that
matches your environment.

macOS with Homebrew:

```bash
brew install openjdk@21 python@3.12 git
export JAVA_HOME="$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
```

Ubuntu or Debian:

```bash
sudo apt-get update
sudo apt-get install -y openjdk-21-jdk python3 python3-venv git
```

Windows PowerShell:

```powershell
winget install EclipseAdoptium.Temurin.21.JDK
winget install Python.Python.3.12
winget install Git.Git
```

If a distribution does not provide JDK 21, install it from the
[Adoptium Temurin 21 downloads](https://adoptium.net/temurin/releases/?version=21).
Python and Git installers are available from [python.org](https://www.python.org/downloads/)
and [git-scm.com](https://git-scm.com/downloads). On Windows, use `py -3` in
place of `python3` in the commands below.

Verify the installation:

```bash
java -version
python3 --version
git --version
```

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements-dev.txt
```

Local development, the demo, and the integration tests use the Moto endpoint
and do not require an AWS account or AWS credentials. The start-to-finish local
flow is in the [README quick start](../README.md#quick-start-with-the-local-aws-emulator)
and [local development guide](local-development.md).

### AWS operations

The deployment, failure-injection, and teardown sections additionally assume:

- an AWS account and credentials permitted to create and delete the Terraform
  resources;
- Terraform 1.9 or newer;
- AWS CLI v2;
- Helm 3;
- kubectl, plus a kubeconfig for the target EKS cluster (for example, from
  `aws eks update-kubeconfig`);
- JDK 21 and the Maven wrapper, or Docker, to build the service image. Without
  Docker, `scripts/deploy-aws.sh` uses the Jib Maven plugin;
- k6 only when running the k6 scenario from a workstation; see
  [load/README.md](../load/README.md) for the in-cluster Job alternative.

Use the official installers for these tools, or Homebrew on macOS:

```bash
brew install terraform awscli helm kubectl k6
```

Official installation guides:

- [Terraform](https://developer.hashicorp.com/terraform/install)
- [AWS CLI v2](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html)
- [Helm](https://helm.sh/docs/intro/install/)
- [kubectl](https://kubernetes.io/docs/tasks/tools/)
- [Docker](https://docs.docker.com/get-docker/) (optional)
- [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/) (optional)

Configure the credential profile and Region as described in
[AWS Deployment](../README.md#aws-deployment). Keep the profile Region,
Terraform `aws_region`, and kubeconfig Region aligned.

## Deployment

1. Apply Terraform:

   ```bash
   terraform -chdir=infra/terraform init
   terraform -chdir=infra/terraform apply
   ```

2. Deploy the image and Helm chart:

   ```bash
   ./scripts/deploy-aws.sh
   ```

3. Verify the rollout:

   ```bash
   kubectl -n fraud-detection get deployments,pods,hpa,pdb,services
   kubectl -n fraud-detection rollout status deployment/fraud-detection-api
   kubectl -n fraud-detection rollout status deployment/fraud-detection-worker
   ```

4. Read the service output:

   ```bash
   kubectl -n fraud-detection port-forward svc/fraud-detection-api 8080:80
   curl -s http://127.0.0.1:8080/actuator/health
   ```

## Health and Metrics

The health endpoint reports liveness and readiness groups:

```bash
curl http://127.0.0.1:8080/actuator/health/liveness
curl http://127.0.0.1:8080/actuator/health/readiness
```

Prometheus metrics are exposed at:

```bash
curl -s http://127.0.0.1:8080/actuator/prometheus | grep fraud
```

Useful meters:

- `fraud_transactions_accepted_total`
- `fraud_transactions_processed_total`
- `fraud_transactions_flagged_total`
- `fraud_transactions_duplicates_total`
- `fraud_transactions_processing_failures_total`
- `fraud_ingestion_latency_seconds`
- `fraud_detection_latency_seconds`
- `fraud_alerts_published_total`

## CloudWatch Logs

The log group is the Terraform output `cloudwatch_log_group`, for example
`/fraud-detection/dev/app`.

Recent fraud alerts:

```sql
fields @timestamp, event, transactionId, traceId, ruleIds, accountIdMasked, amount, currency, detectionLatencyMs
| filter event = "FRAUD_ALERT"
| sort @timestamp desc
| limit 50
```

Trace one request across API and worker:

```sql
fields @timestamp, component, event, transactionId, traceId, ruleIds, detectionLatencyMs
| filter traceId = "replace-with-trace-id"
| sort @timestamp asc
```

Detection latency:

```sql
fields detectionLatencyMs
| filter event = "FRAUD_ALERT" or event = "TRANSACTION_PROCESSED"
| stats count() as decisions,
        pct(detectionLatencyMs, 95) as p95Ms,
        pct(detectionLatencyMs, 99) as p99Ms
```

Processing failures:

```sql
fields @timestamp, level, logger_name, message, traceId, transactionId
| filter event = "MESSAGE_PROCESSING_FAILED"
| sort @timestamp desc
```

## Alert Triage

1. Open the SNS alert or the CloudWatch alarm notification.
2. Read the alert payload's `transactionId`, `ruleHits`, `amount`, `currency`,
   and `traceId`.
3. Search the log group by `transactionId` to inspect the API accepted event
   and the worker decision.
4. Confirm the rule behavior against the configured thresholds.
5. If the alert indicates rule tuning, change the Helm rules configuration and
   roll out a new ConfigMap.

The alert payload intentionally uses `accountIdMasked`; the full account ID is
present in the queue message, not in normal application log fields.

## Dead-Letter Queue

Alarm name: `<project>-<environment>-dlq-not-empty`.

Inspect the DLQ:

```bash
aws sqs get-queue-attributes \
  --queue-url "$(terraform -chdir=infra/terraform output -raw sqs_dlq_url)" \
  --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible
```

Receive a sample message without deleting it:

```bash
aws sqs receive-message \
  --queue-url "$(terraform -chdir=infra/terraform output -raw sqs_dlq_url)" \
  --max-number-of-messages 1 \
  --visibility-timeout 30
```

After fixing the cause, redrive messages to the main queue:

```bash
aws sqs start-message-move-task \
  --source-arn "$(aws sqs get-queue-attributes \
    --queue-url "$(terraform -chdir=infra/terraform output -raw sqs_dlq_url)" \
    --attribute-names QueueArn --query 'Attributes.QueueArn' --output text)" \
  --destination-arn "$(aws sqs get-queue-attributes \
    --queue-url "$(terraform -chdir=infra/terraform output -raw sqs_queue_url)" \
    --attribute-names QueueArn --query 'Attributes.QueueArn' --output text)"
```

Do not redrive poison messages that cannot ever succeed. Fix the producer,
discard the message, or transform it before replay.

## Rule Changes

The rules are rendered into the Helm ConfigMap. Changing either the chart
values or a local values file triggers a pod rollout because the ConfigMap
checksum is part of the pod template.

Example:

```bash
helm upgrade fraud-detection deploy/helm/fraud-detection \
  --namespace fraud-detection \
  --reuse-values \
  --set rules.defaultAmountThreshold=12000 \
  --set "rules.suspiciousAccounts={acct-north-001,acct-south-002}"
```

Verify that the new pods are ready and that no webhook or admission policy
blocks the rollout.

## Failed or Backlogged SQS Processing

Check queue depth:

```bash
aws sqs get-queue-attributes \
  --queue-url "$(terraform -chdir=infra/terraform output -raw sqs_queue_url)" \
  --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible
```

Check worker logs:

```bash
kubectl -n fraud-detection logs deployment/fraud-detection-worker --tail=200
```

Check IAM and network access:

```bash
kubectl -n fraud-detection describe serviceaccount fraud-worker
kubectl -n fraud-detection exec deployment/fraud-detection-worker -- env | grep -E 'AWS_|SQS_|SNS_|IDEMPOTENCY'
```

If the nodes cannot reach SQS, confirm the private-subnet routes and NAT
gateways. If the roles are wrong, compare the service account annotation with
the Terraform output `worker_role_arn`.

## HPA Not Scaling

Check that metrics are available:

```bash
kubectl get apiservice v1beta1.metrics.k8s.io
kubectl -n kube-system get pods -l k8s-app=metrics-server
kubectl -n fraud-detection get hpa fraud-detection-api -o describe
```

The deployment script installs `metrics-server`. If the metrics API is
unavailable, HPA reports `Unknown` metrics. Reinstall or repair metrics-server
before running a load test.

If the HPA requests more replicas but pods stay `Pending`, check node capacity
first. The managed node group has a fixed desired size and no cluster
autoscaler, so the HPA can only schedule as many pods as the nodes can hold.
Scale the node group or install a node autoscaler before treating the replica
count as a capacity limit.

## Failure Injection

Run a load source before injecting failures. The k6 scenario in
[load/transactions.js](../load/transactions.js) is one option.

### Pod Failure

```bash
./scripts/resilience/eks-pod-failure.sh api
./scripts/resilience/eks-pod-failure.sh worker
```

### Node Failure

This is destructive. Use a non-production cluster and confirm the command:

```bash
CONFIRM_NODE_FAILURE=YES AWS_REGION=us-east-1 \
  ./scripts/resilience/eks-node-failure.sh
```

After the fault, verify:

- Deployments have the desired number of ready replicas.
- HPA reports current and desired replicas.
- SQS visible and in-flight counts return to zero.
- The DLQ is empty.
- CloudWatch Logs contain decisions for transactions sent during the fault.

## Graceful Shutdown

The worker handles `SIGTERM` by stopping new receives and waiting for the
current poll cycle and message processing to finish. Kubernetes gives the pod a
45-second termination grace period by default, while the poller's internal
shutdown wait is 35 seconds. On a local run, send `SIGTERM` to the worker and
allow it to exit before killing it.

## Incident Recovery

- SQS, SNS, DynamoDB, and CloudWatch are managed multi-AZ services. The main
  application-state recovery path is message redelivery and the idempotency
  table.
- If a deployment is bad, roll back:

  ```bash
  helm -n fraud-detection rollback fraud-detection
  ```

- If an AZ is lost, the remaining replicas continue to serve. The managed node
  group replaces lost capacity. Confirm that the HPA minimum is at least two
  and that topology spread is enabled.

## Teardown

```bash
helm uninstall fraud-detection -n fraud-detection
helm uninstall metrics-server -n kube-system
terraform -chdir=infra/terraform destroy
```

EKS, NAT gateways, and worker nodes incur cost while they exist. Destroy the
stack after the evaluation window if the environment is not needed.
