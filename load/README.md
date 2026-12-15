# Load Testing

The k6 scenario submits a mix of clean and fraudulent transactions at a fixed
arrival rate. It checks the HTTP `202` response and sets latency and error-rate
thresholds for the ingestion API.

## Local API

```bash
BASE_URL=http://127.0.0.1:8080 RATE=50 DURATION=2m FRAUD_RATIO=0.1 \
  k6 run load/transactions.js
```

## EKS

Start a port-forward in one terminal:

```bash
kubectl -n fraud-detection port-forward svc/fraud-detection-api 8080:80
```

Then run k6:

```bash
BASE_URL=http://127.0.0.1:8080 RATE=100 DURATION=10m FRAUD_RATIO=0.1 \
  k6 run load/transactions.js
```

For the load test to be valid, `metrics-server` must be installed and the HPA
objects must be able to observe CPU utilization. Observe:

```bash
kubectl -n fraud-detection get hpa -w
kubectl -n fraud-detection get pods -w
```

## What to Verify

- API p95 is below 200 ms.
- Request failure rate is below 1%.
- HPA increases replicas as CPU rises and returns toward the minimum after the
  run.
- The DLQ remains empty.
- CloudWatch Logs contain `FRAUD_ALERT` events for the expected proportion of
  fraudulent transactions.
- `fraud.detection.latency` and `fraud.transactions.*` metrics show processing
  throughput and latency.

For end-to-end latency, query CloudWatch Logs Insights:

```sql
fields @timestamp, event, transactionId, traceId, detectionLatencyMs
| filter event = "FRAUD_ALERT" or event = "TRANSACTION_PROCESSED"
| stats pct(detectionLatencyMs, 95) as p95DetectionLatencyMs,
        pct(detectionLatencyMs, 99) as p99DetectionLatencyMs,
        count() as decisions
```

The local Moto environment is useful for functional verification; its
throughput is limited by the emulator process and should not be presented as a
production performance result.
