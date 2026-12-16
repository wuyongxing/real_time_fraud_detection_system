# Requirements Traceability

Each requirement from the [project brief](requirements.md) maps to code,
tests, and operational evidence.

| Requirement | Implementation | Verification |
|---|---|---|
| Analyze financial transactions in real time | API accepts transactions and enqueues them; worker long-polls SQS and evaluates them asynchronously | Unit tests for API and worker; `TransactionFlowIT`; local demo |
| Use a simple rule-based detection mechanism | `AmountThresholdRule` and `SuspiciousAccountRule` in the pure Java domain module | `AmountThresholdRuleTest`, `SuspiciousAccountRuleTest`, `RuleEngineTest` |
| Notify on a fraudulent transaction | Structured `FRAUD_ALERT` log event plus SNS publication | SNS and logging tests in `TransactionFlowIT`; local demo; CloudWatch metric filter and alarms |
| Deploy on a Kubernetes cluster on a cloud platform | Terraform provisions EKS; Helm chart deploys API and worker | `helm lint`, `helm template`, `terraform fmt`, `terraform validate`; EKS 1.36 deployment in `ap-southeast-2` verified on 2026-12-16 |
| Use Deployment, Service, and HPA | `deployment-api.yaml`, `deployment-worker.yaml`, `service-api.yaml`, `hpa-api.yaml`, `hpa-worker.yaml` | Helm rendering and EKS runtime checks; HPA scaled API to 8 and worker to 7 desired replicas at 100 TPS, then returned to 2 |
| Use a message queue for incoming transactions | SQS queue with DLQ policy, publisher, and poller | Unit tests, local provisioning, `TransactionFlowIT` |
| Handle real-time data with low latency | Long polling, batch receive, async detection, no synchronous rule call in the request path; HPA | In-cluster k6 at 100 TPS for 10 minutes: API p95 18.79 ms, detection p95 approximately 62 ms |
| Use distributed logging through a cloud-native service | JSON logs with correlation IDs shipped by `CloudWatchLogsAppender`; trace ID propagated through SQS attributes | `TransactionFlowIT` checks API and worker events with the same `traceId`; Helm/IRSA configuration |
| Unit tests with JUnit | JUnit 5 tests in `fraud-domain` and `fraud-service` | `./mvnw test` |
| Integration tests for queue and logging services | `TransactionFlowIT` uses real AWS SDK v2 clients against Moto | `./scripts/run-integration-tests.sh` |
| Simulate fraudulent transactions | Local demo and k6 scenario | `scripts/local/demo.py`, `load/transactions.js` |
| Resilience testing for pod and node failures | Local worker restart test and EKS scripts in `scripts/resilience/` | Local worker restart (0 lost); EKS worker pod failure (2,000 processed, no duplicate alerts); EKS node termination and replacement; results in [`docs/test-results/README.md`](test-results/README.md) |
| README with deploy and test instructions | [README](../README.md) | Reviewed commands; local demo and integration script |
| Architecture diagrams and design choices | [Architecture](architecture.md) and [ADRs](adr/) | Documentation review |
| Source code repository | Repository root with Maven modules, tests, infrastructure, and scripts | This checkout |
| Kubernetes manifests or Helm charts | `deploy/helm/fraud-detection/` | `helm lint` and `helm template` |
| Test coverage report | JaCoCo reports for both modules; CI artifact upload | `./mvnw verify`; [`docs/test-results/README.md`](test-results/README.md) |
| Resilience test results | Recorded local and EKS results | [`docs/test-results/README.md`](test-results/README.md) |
| Documentation | README, architecture, ADRs, runbook, test plan, traceability | This documentation set |

## Deliverables

- **Source repository**: the root of this project, with Maven wrapper and
  GitHub Actions workflow.
- **Kubernetes deployment**: [Helm chart](../deploy/helm/fraud-detection/) and
  [`scripts/deploy-aws.sh`](../scripts/deploy-aws.sh).
- **Test coverage report**: JaCoCo HTML/XML output under `target/site/jacoco`
  and the report under [`docs/test-results/`](test-results/README.md).
- **Resilience test results**: [`docs/test-results/`](test-results/README.md).
- **Documentation**: README and the `docs/` directory.
