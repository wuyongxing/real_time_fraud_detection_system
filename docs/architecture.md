# Architecture

## Goals

The system must accept financial transactions, evaluate deterministic fraud
rules near real time, notify operators, and remain available through pod and
node failures. The implementation uses AWS managed services behind a
Kubernetes-native deployment.

## Runtime View

```mermaid
flowchart LR
    Client[Client or transaction simulator]
    subgraph EKS[Amazon EKS namespace: fraud-detection]
        Service[Service: fraud-detection-api]
        API[API Deployment: fraud-detection-api]
        Worker[Worker Deployment: fraud-detection-worker]
        Rules[(ConfigMap: rules)]
    end
    Queue[SQS: transactions]
    DLQ[SQS: DLQ]
    Topic[SNS: fraud alerts]
    Table[(DynamoDB: processed transactions)]
    Logs[(CloudWatch Logs)]
    Alarms[CloudWatch alarms]
    Metrics[Prometheus metrics endpoint]

    Client -->|POST /api/v1/transactions| Service
    Service --> API
    API -->|SendMessage| Queue
    Queue -->|long poll| Worker
    Queue -->|redrive after 5 receives| DLQ
    Worker --> Rules
    Worker -->|claim and finalize| Table
    Worker -->|fraud alert| Topic
    API -->|JSON logs| Logs
    Worker -->|JSON logs| Logs
    Logs -->|metric filter| Alarms
    Alarms --> Topic
    API --> Metrics
    Worker --> Metrics
```

The API and worker are separate Kubernetes Deployments built from the same
image. The API enables only the HTTP ingestion component; the worker enables
only the SQS consumer and detection component. The shared image keeps the
domain model and observability configuration consistent.

Each worker pod runs a configurable number of SQS polling loops
(`fraud.worker.poller-threads`, eight by default) so that network waits for
DynamoDB, SQS, and SNS are overlapped. Message-level idempotency still protects
against duplicate deliveries, and HPA scales the number of worker pods.

## AWS View

```mermaid
flowchart TB
    subgraph Region[AWS Region]
        subgraph VPC[VPC across two availability zones]
            subgraph Private[Private subnets]
                subgraph EKS[EKS cluster]
                    APIPods[API pods]
                    WorkerPods[Worker pods]
                end
                NAT[NAT gateways]
            end
        end
        ECR[ECR repository]
        SQS[SQS queue and DLQ]
        SNS[SNS topic]
        DDB[DynamoDB table]
        CW[CloudWatch Logs and alarms]
        IAM[IAM roles for service accounts]
    end

    APIPods --> SQS
    WorkerPods --> SQS
    WorkerPods --> SNS
    WorkerPods --> DDB
    APIPods --> CW
    WorkerPods --> CW
    IAM -.-> APIPods
    IAM -.-> WorkerPods
    EKS --> ECR
    Private --> NAT
```

Terraform creates the VPC, EKS cluster, managed node group, ECR repository,
SQS queue and dead-letter queue, SNS topic, DynamoDB table, CloudWatch log
group, alarms, and the two IRSA roles. The Helm chart creates the Kubernetes
Deployments, Service, ServiceAccounts, rules ConfigMap, HPAs, and
PodDisruptionBudgets.

## Transaction Flow

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as API
    participant Q as SQS
    participant W as Worker
    participant D as DynamoDB
    participant L as CloudWatch Logs
    participant N as SNS

    C->>A: POST /api/v1/transactions (X-Correlation-ID)
    A->>A: Validate fields and build the domain transaction
    A->>Q: SendMessage with traceId and enqueuedAt
    A-->>C: 202 Accepted
    A->>L: event=TRANSACTION_ACCEPTED, traceId=...
    Q->>W: Long-polled batch
    W->>D: Conditional claim (PROCESSING, lease, claim_token)
    alt already claimed or processed
        W->>Q: Delete duplicate message
    else new or retryable claim
        W->>W: Evaluate configured rules
        W->>L: event=FRAUD_ALERT or TRANSACTION_PROCESSED
        opt fraud
            W->>N: Publish alert JSON with routing attributes
        end
        W->>D: Mark PROCESSED with claim token check
        W->>Q: Delete message
    end
```

## Request Contract

`POST /api/v1/transactions` accepts JSON such as:

```json
{
  "transactionId": "tx-2026-0001",
  "accountId": "acct-demo-001",
  "amount": 12500.00,
  "currency": "USD",
  "merchantId": "merchant-001",
  "merchantCategory": "electronics",
  "countryCode": "US",
  "occurredAt": "2026-01-15T10:15:30Z"
}
```

A valid request returns `202 Accepted` with the transaction ID, status
`ACCEPTED`, and the correlation ID. Validation failures return `400 Bad
Request` with field-specific errors. A queue failure returns `503 Service
Unavailable` so the client can retry.

## Rules

The domain module contains a pure Java rule engine with two initial rules:

| Rule | Behavior |
|---|---|
| `AMOUNT_THRESHOLD` | Flags a transaction when its amount is strictly greater than the configured threshold for its currency. A default threshold applies to unlisted currencies. |
| `SUSPICIOUS_ACCOUNT` | Flags a transaction when its account ID is in the configured suspicious-account list. Matching is case-insensitive and trims surrounding whitespace. |

The engine evaluates every rule and returns all matches. Every alert includes
the rule IDs and human-readable reasons. Rules are configured through a
Kubernetes ConfigMap or the equivalent Spring properties; there is no
model-service or training dependency.

## Delivery and Failure Semantics

SQS Standard provides high throughput and at-least-once delivery. The worker
deletes a message only after the rule decision and, for fraud, the SNS publish
have completed. A receive failure leaves the message for SQS redelivery. The
queue redrive policy moves messages to the dead-letter queue after five
receive attempts.

Duplicate suppression uses a DynamoDB item per transaction:

1. The worker attempts a conditional `PutItem` for `PROCESSING` with a unique
   `claim_token` and a 20-second lease. The lease is intentionally shorter than
   the 30-second SQS visibility timeout so a crashed worker's message becomes
   claimable again when it is redelivered.
2. A second delivery while the lease is active, or after the item is
   `PROCESSED`, cannot acquire a claim and is deleted as a duplicate.
3. A successful decision updates the item to `PROCESSED` only if the claim
   token still matches.
4. A failed decision releases the claim to `FAILED`, allowing another attempt.
5. A TTL removes completed items after seven days.

The system does not claim exactly-once side effects. If a worker crashes after
SNS accepted an alert but before the DynamoDB finalization, a later retry may
publish the same alert again. This window is documented in
[ADR-0003](adr/0003-at-least-once-idempotency.md). It is the standard tradeoff
for an at-least-once queue with an external notification side effect.

## High Availability

- Two API and two worker replicas by default.
- Pods use best-effort topology spread constraints (`ScheduleAnyway`) across
  availability zones and hosts.
- Rolling updates surge one pod and make zero pods unavailable at a time.
- PodDisruptionBudgets keep at least one replica available during voluntary
  disruptions.
- Readiness, liveness, and startup probes use Spring Boot health groups.
- HPA objects scale API and worker Deployments on CPU utilization. The
  `metrics-server` prerequisite is installed by `scripts/deploy-aws.sh`.
- The managed node group has a fixed desired size and no cluster autoscaler.
  HPA scale-out can therefore create pods that remain pending when nodes are
  full. After node replacement, existing pods are not automatically rebalanced
  onto the new node.
- The worker stops accepting new messages on SIGTERM, finishes the current
  message, and deletes it before exiting.
- Managed SQS, DynamoDB, SNS, and CloudWatch remove single-broker state from
  the data path.

The EKS control plane is managed by AWS. Application nodes run in private
subnets behind NAT gateways in both availability zones by default.

## Observability

All application logs are JSON and include `traceId` whenever the request
supplied or the API generated one. The API returns the correlation ID in the
`X-Correlation-ID` header. The same value is stored on the SQS message and
restored into the worker's MDC, so API and worker events can be joined.

Structured events use a top-level `event` field:

- `TRANSACTION_ACCEPTED`
- `TRANSACTION_PROCESSED`
- `FRAUD_ALERT`
- `MESSAGE_PROCESSING_FAILED`

The `CloudWatchLogsAppender` ships the JSON stream asynchronously to the
configured CloudWatch log group. A stream is created per process. The console
appender remains active as a fallback. CloudWatch metric filters count
`FRAUD_ALERT` events and the alarm notifies the alert topic. A second alarm
fires when the DLQ has visible messages.

Prometheus-format metrics are exposed at `/actuator/prometheus`, including
accepted, processed, flagged, duplicate, failed, and latency meters. Helm adds
scrape annotations to both workloads.

## Security

- Pods use separate IRSA roles for the API and worker. The API can send to the
  transaction queue and write logs; the worker can consume messages, publish
  alerts, update the idempotency table, and write logs.
- The service declares the AWS STS SDK module so the SDK default credentials
  chain can use the IRSA web-identity token instead of falling back to the node
  instance role.
- No AWS access keys are stored in Kubernetes manifests or images.
- Containers run as UID 10001 with a read-only root filesystem, no privilege
  escalation, all capabilities dropped, and a RuntimeDefault seccomp profile.
- Account IDs are masked in logs and alert payloads; complete account IDs are
  not emitted as log fields.
- The API Service is a ClusterIP service by default. The included access
  procedure uses `kubectl port-forward`; expose it through an ALB or other
  ingress controller only after adding authentication and network controls.

## Deliberate Scope Boundaries

- Rule-based detection only; no machine-learning model or external scoring
  service.
- No real card-network or banking-core integration.
- No multi-region active-active deployment.
- No customer-facing UI or case-management system.
- No full PCI-DSS implementation.

See the [design decision records](adr/) for the reasoning behind the major
choices.
