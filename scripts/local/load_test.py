#!/usr/bin/env python3
"""Send a load run to an API and verify its AWS-backed outcomes.

The default configuration targets the local Moto environment. The same harness
can verify a deployed AWS stack by omitting AWS_ENDPOINT_URL and supplying the
real resources, credentials, and API endpoint. Moto limits throughput, so use
the k6 scenario for the production performance target.
"""

from __future__ import annotations

import json
import math
import os
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

import boto3


API_SLO_P95_MS = 200.0
DETECTION_SLO_P95_MS = 2000.0


def main() -> None:
    region = required_env("AWS_REGION")
    endpoint = os.environ.get("AWS_ENDPOINT_URL") or None
    table_name = required_env("IDEMPOTENCY_TABLE_NAME")
    alert_queue_url = (
        os.environ.get("ALERT_QUEUE_URL")
        or os.environ.get("LOCAL_ALERT_QUEUE_URL")
        or ""
    )
    if not alert_queue_url:
        raise SystemExit(
            "Missing environment variable ALERT_QUEUE_URL or LOCAL_ALERT_QUEUE_URL"
        )
    log_group = required_env("CLOUDWATCH_LOG_GROUP")

    transaction_count = int(os.environ.get("LOAD_TRANSACTIONS", "300"))
    rate = float(os.environ.get("LOAD_RATE", "25"))
    fraud_ratio = float(os.environ.get("LOAD_FRAUD_RATIO", "0.15"))
    base_url = os.environ.get("API_BASE_URL", "http://127.0.0.1:8080")
    run_id = uuid.uuid4().hex[:8]
    prefix = f"load-{run_id}"
    cases = build_cases(prefix, transaction_count, fraud_ratio)
    expected_fraud = {case["transactionId"] for case in cases if case["isFraud"]}

    dynamodb = boto3.client("dynamodb", region_name=region, endpoint_url=endpoint)
    sqs = boto3.client("sqs", region_name=region, endpoint_url=endpoint)
    logs = boto3.client("logs", region_name=region, endpoint_url=endpoint)

    drain_queue(sqs, alert_queue_url)

    print(f"Sending {transaction_count} transactions at up to {rate:.1f} TPS (run {run_id})")
    http_result = send_cases(base_url, cases, rate)

    deadline = time.monotonic() + int(os.environ.get("LOAD_TIMEOUT_SECONDS", "180"))
    processed = processed_count(dynamodb, table_name, prefix)
    while processed < transaction_count and time.monotonic() < deadline:
        time.sleep(1)
        processed = processed_count(dynamodb, table_name, prefix)

    time.sleep(3)
    alerts = drain_alerts(sqs, alert_queue_url)
    alert_ids = [alert.get("transactionId") for alert in alerts if alert]
    duplicate_alerts = sorted(
        transaction_id
        for transaction_id in set(alert_ids)
        if alert_ids.count(transaction_id) > 1
    )
    unexpected_alerts = sorted(set(alert_ids) - expected_fraud)
    missing_alerts = sorted(expected_fraud - set(alert_ids))
    dlq_messages = dlq_count(sqs)

    log_events = await_decision_logs(logs, log_group, prefix, transaction_count)
    detection_latencies = [
        float(event["detectionLatencyMs"])
        for event in log_events
        if "detectionLatencyMs" in event
    ]
    api_p95 = percentile(http_result["latenciesMs"], 95)
    detection_p95 = percentile(detection_latencies, 95)

    result = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "runId": run_id,
        "transactions": transaction_count,
        "rateTarget": rate,
        "httpAccepted": http_result["accepted"],
        "httpFailed": http_result["failed"],
        "apiLatencyMs": percentile_summary(http_result["latenciesMs"]),
        "processed": processed,
        "expectedFraudAlerts": len(expected_fraud),
        "alertsReceived": len(alert_ids),
        "missingAlertIds": missing_alerts,
        "unexpectedAlertIds": unexpected_alerts,
        "duplicateAlertIds": duplicate_alerts,
        "dlqMessages": dlq_messages,
        "decisionLogs": len(log_events),
        "detectionLatencyMs": percentile_summary(detection_latencies),
        "apiP95Below200ms": api_p95 is not None and api_p95 < API_SLO_P95_MS,
        "detectionP95Below2000ms": detection_p95 is not None and detection_p95 < DETECTION_SLO_P95_MS,
        "correctnessOk": (
            processed == transaction_count
            and http_result["failed"] == 0
            and not missing_alerts
            and not unexpected_alerts
            and not duplicate_alerts
            and dlq_messages == 0
            and len(log_events) == transaction_count
        ),
    }
    result_path = Path(os.environ.get("LOAD_RESULT_PATH", ".local/load-result.json"))
    result_path.parent.mkdir(parents=True, exist_ok=True)
    result_path.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")

    print("\nLoad result:")
    print(f"  HTTP accepted:             {result['httpAccepted']}")
    print(f"  HTTP failed:               {result['httpFailed']}")
    print(f"  API latency p50/p95/p99:   {format_triplet(result['apiLatencyMs'])} ms")
    print(f"  Processed:                 {processed}/{transaction_count}")
    print(f"  Detection latency p50/p95/p99: {format_triplet(result['detectionLatencyMs'])} ms")
    print(f"  Fraud alerts:              {len(alert_ids)} (expected {len(expected_fraud)})")
    print(f"  Missing/unexpected/dupes:  {len(missing_alerts)}/{len(unexpected_alerts)}/{len(duplicate_alerts)}")
    print(f"  DLQ messages:              {dlq_messages}")
    print(f"  API p95 target:            {result['apiP95Below200ms']}")
    print(f"  Detection p95 target:      {result['detectionP95Below2000ms']}")
    print(f"  Result file:               {result_path}")

    if not result["correctnessOk"]:
        raise SystemExit("Load test failed correctness checks")
    if os.environ.get("LOAD_ENFORCE_SLO", "false") == "true" and not (
        result["apiP95Below200ms"] and result["detectionP95Below2000ms"]
    ):
        raise SystemExit("Load test missed a latency target")


def build_cases(prefix: str, count: int, fraud_ratio: float) -> list[dict]:
    cases = []
    for index in range(count):
        is_fraud = ((index + 1) / count) <= fraud_ratio
        cases.append(
            {
                "transactionId": f"{prefix}-{index:05d}",
                "isFraud": is_fraud,
                "accountId": "acct-load-fraud" if is_fraud else "acct-load-clean",
                "amount": 15000.00 if is_fraud else 125.00,
            }
        )
    return cases


def send_cases(base_url: str, cases: list[dict], rate: float) -> dict:
    latencies: list[float] = []
    accepted = 0
    failed = 0
    interval = 1.0 / rate if rate > 0 else 0
    start = time.monotonic()

    def send(case: dict) -> tuple[bool, float]:
        payload = {
            "transactionId": case["transactionId"],
            "accountId": case["accountId"],
            "amount": case["amount"],
            "currency": "USD",
            "merchantId": "merchant-load",
            "merchantCategory": "retail",
            "countryCode": "US",
            "occurredAt": datetime.now(timezone.utc).isoformat(),
        }
        request = urllib.request.Request(
            f"{base_url}/api/v1/transactions",
            data=json.dumps(payload).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "X-Correlation-ID": case["transactionId"],
            },
            method="POST",
        )
        request_start = time.perf_counter()
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                ok = response.status == 202
        except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError):
            ok = False
        return ok, (time.perf_counter() - request_start) * 1000

    with ThreadPoolExecutor(max_workers=max(4, min(64, int(rate) or 4))) as executor:
        futures = []
        for index, case in enumerate(cases):
            target = start + interval * index
            wait = target - time.monotonic()
            if wait > 0:
                time.sleep(wait)
            futures.append(executor.submit(send, case))
        for future in futures:
            ok, latency = future.result()
            latencies.append(latency)
            if ok:
                accepted += 1
            else:
                failed += 1
    return {"accepted": accepted, "failed": failed, "latenciesMs": latencies}


def processed_count(dynamodb, table_name: str, prefix: str) -> int:
    count = 0
    last_key = None
    while True:
        kwargs = {
            "TableName": table_name,
            "FilterExpression": "begins_with(transaction_id, :prefix) AND #status = :processed",
            "ExpressionAttributeNames": {"#status": "status"},
            "ExpressionAttributeValues": {
                ":prefix": {"S": prefix},
                ":processed": {"S": "PROCESSED"},
            },
            "ProjectionExpression": "transaction_id",
        }
        if last_key:
            kwargs["ExclusiveStartKey"] = last_key
        response = dynamodb.scan(**kwargs)
        count += len(response.get("Items", []))
        last_key = response.get("LastEvaluatedKey")
        if not last_key:
            return count


def await_decision_logs(logs, log_group: str, prefix: str, expected: int) -> list[dict]:
    deadline = time.monotonic() + 30
    events: list[dict] = []
    while time.monotonic() < deadline:
        events = decision_logs(logs, log_group, prefix)
        if len(events) >= expected:
            return events
        time.sleep(1)
    return events


def decision_logs(logs, log_group: str, prefix: str) -> list[dict]:
    start_time = int((time.time() - 900) * 1000)
    events: list[dict] = []
    next_token = None
    while True:
        query = {
            "logGroupName": log_group,
            "startTime": start_time,
            "limit": 10_000,
        }
        if next_token:
            query["nextToken"] = next_token
        response = logs.filter_log_events(**query)
        for event in response.get("events", []):
            try:
                payload = json.loads(event["message"])
            except (KeyError, json.JSONDecodeError):
                continue
            transaction_id = payload.get("transactionId", "")
            if not transaction_id.startswith(prefix):
                continue
            if payload.get("event") in {"TRANSACTION_PROCESSED", "FRAUD_ALERT"}:
                events.append(payload)
        next_token = response.get("nextToken")
        if not next_token:
            return events


def drain_queue(sqs, queue_url: str) -> None:
    while True:
        messages = sqs.receive_message(
            QueueUrl=queue_url,
            MaxNumberOfMessages=10,
            WaitTimeSeconds=0,
            VisibilityTimeout=1,
        ).get("Messages", [])
        if not messages:
            return
        for message in messages:
            sqs.delete_message(QueueUrl=queue_url, ReceiptHandle=message["ReceiptHandle"])


def drain_alerts(sqs, queue_url: str, quiet_polls: int = 3) -> list[dict]:
    messages = []
    quiet = 0
    while True:
        batch = sqs.receive_message(
            QueueUrl=queue_url,
            MaxNumberOfMessages=10,
            WaitTimeSeconds=1,
            VisibilityTimeout=1,
        ).get("Messages", [])
        if not batch:
            quiet += 1
            if quiet >= quiet_polls:
                break
            continue
        quiet = 0
        for message in batch:
            sqs.delete_message(QueueUrl=queue_url, ReceiptHandle=message["ReceiptHandle"])
            alert = parse_alert(message["Body"])
            if alert:
                messages.append(alert)
    return messages


def parse_alert(body: str) -> dict | None:
    try:
        envelope = json.loads(body)
    except json.JSONDecodeError:
        return None
    if envelope.get("Type") == "Notification":
        try:
            alert = json.loads(envelope.get("Message", "{}"))
        except json.JSONDecodeError:
            return None
        return alert if alert.get("transactionId") else None
    if envelope.get("Type") == "SubscriptionConfirmation":
        return None
    return envelope if envelope.get("transactionId") else None


def dlq_count(sqs) -> int:
    response = sqs.get_queue_attributes(
        QueueUrl=os.environ["SQS_DLQ_URL"],
        AttributeNames=["ApproximateNumberOfMessages"],
    )
    return int(response["Attributes"].get("ApproximateNumberOfMessages", "0"))


def percentile(values: list[float], percentile_value: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    rank = math.ceil(percentile_value / 100.0 * len(ordered))
    return ordered[max(0, min(rank - 1, len(ordered) - 1))]


def percentile_summary(values: list[float]) -> dict[str, float | None]:
    return {
        "p50": percentile(values, 50),
        "p95": percentile(values, 95),
        "p99": percentile(values, 99),
        "count": len(values),
    }


def format_triplet(summary: dict) -> str:
    def value(key: str) -> str:
        number = summary.get(key)
        return "n/a" if number is None else f"{number:.1f}"

    return f"{value('p50')}/{value('p95')}/{value('p99')}"


def required_env(name: str) -> str:
    value = os.environ.get(name)
    if not value:
        raise SystemExit(f"Missing environment variable {name}. Run: source .local/env.sh")
    return value


if __name__ == "__main__":
    main()
