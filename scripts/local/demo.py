#!/usr/bin/env python3
"""Submit a small, deterministic set of transactions to a running stack.

The script expects both the API process and the worker process to be running.
It defaults to the local Moto environment when AWS_ENDPOINT_URL is set. It can
also verify a deployed AWS stack when the endpoint is omitted and the real
resource values are supplied. It verifies the two configured rules, the
idempotency table, and the SNS to SQS alert path.
"""

from __future__ import annotations

import json
import os
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path

import boto3


def required_env(name: str) -> str:
    value = os.environ.get(name)
    if not value:
        raise SystemExit(f"Missing environment variable {name}. Run: source .local/env.sh")
    return value


def main() -> None:
    base_url = os.environ.get("API_BASE_URL", "http://127.0.0.1:8080")
    region = required_env("AWS_REGION")
    endpoint_url = os.environ.get("AWS_ENDPOINT_URL") or None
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

    kwargs = {"region_name": region}
    if endpoint_url:
        kwargs["endpoint_url"] = endpoint_url
    dynamodb = boto3.client("dynamodb", **kwargs)
    sqs = boto3.client("sqs", **kwargs)
    logs = boto3.client("logs", **kwargs)

    sqs.purge_queue(QueueUrl=alert_queue_url)
    run_id = uuid.uuid4().hex[:8]
    cases = [
        {
            "name": "normal",
            "transactionId": f"demo-{run_id}-normal",
            "accountId": "acct-demo-normal",
            "amount": "125.00",
            "expectFlag": False,
        },
        {
            "name": "high-amount",
            "transactionId": f"demo-{run_id}-amount",
            "accountId": "acct-demo-amount",
            "amount": "15000.00",
            "expectFlag": True,
        },
        {
            "name": "suspicious-account",
            "transactionId": f"demo-{run_id}-account",
            "accountId": "acct-suspicious-001",
            "amount": "80.00",
            "expectFlag": True,
        },
    ]

    print(f"Submitting demo transactions with run id {run_id}")
    traces: dict[str, str] = {}
    for case in cases:
        trace_id = f"demo-trace-{run_id}-{case['name']}"
        traces[case["transactionId"]] = trace_id
        status, headers, body = post_transaction(base_url, case, trace_id)
        case["httpStatus"] = status
        case["traceId"] = trace_id
        print(f"  POST {case['name']:<22} -> {status}")
        if status != 202:
            raise SystemExit(f"Transaction submission failed: {status} {body}")
        if headers.get("X-Correlation-ID") != trace_id:
            raise SystemExit("Correlation ID was not preserved by the API")

    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        statuses = {case["transactionId"]: transaction_status(dynamodb, table_name, case["transactionId"])
                    for case in cases}
        if all(status == "PROCESSED" for status in statuses.values()):
            break
        time.sleep(0.5)
    else:
        raise SystemExit(f"Timed out waiting for processing: {statuses}")

    alerts = collect_alerts(sqs, alert_queue_url, expected=2, timeout_seconds=10)
    alert_ids = {alert.get("transactionId") for alert in alerts}
    expected_ids = {case["transactionId"] for case in cases if case["expectFlag"]}
    if alert_ids != expected_ids:
        raise SystemExit(f"Alert mismatch. Expected {sorted(expected_ids)}, got {sorted(alert_ids)}")

    print("\nDetection result:")
    for case in cases:
        flags = case["expectFlag"]
        print(f"  {case['name']:<22} flagged={flags} transactionId={case['transactionId']}")

    print("\nFraud alerts:")
    for alert in alerts:
        print(
            f"  {alert.get('transactionId')} rules={alert.get('ruleHits')} "
            f"amount={alert.get('amount')} {alert.get('currency')} account={alert.get('accountIdMasked')}"
        )

    await_cloudwatch_events(logs, log_group, traces, timeout_seconds=30)
    print(f"\nCloudWatch log group {log_group} contains API and worker events for all demo trace IDs.")
    print("Demo verification passed.")


def post_transaction(base_url: str, case: dict[str, object], trace_id: str) -> tuple[int, dict[str, str], str]:
    payload = {
        "transactionId": case["transactionId"],
        "accountId": case["accountId"],
        "amount": case["amount"],
        "currency": "USD",
        "merchantId": "merchant-demo",
        "merchantCategory": "retail",
        "countryCode": "US",
        "occurredAt": datetime.now(timezone.utc).isoformat(),
    }
    request = urllib.request.Request(
        f"{base_url}/api/v1/transactions",
        data=json.dumps(payload).encode("utf-8"),
        headers={"Content-Type": "application/json", "X-Correlation-ID": trace_id},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, dict(response.headers), response.read().decode("utf-8")
    except urllib.error.HTTPError as error:
        return error.code, dict(error.headers), error.read().decode("utf-8")
    except urllib.error.URLError as error:
        raise SystemExit(f"API is not reachable at {base_url}: {error}") from error


def transaction_status(dynamodb, table_name: str, transaction_id: str) -> str | None:
    response = dynamodb.get_item(
        TableName=table_name,
        Key={"transaction_id": {"S": transaction_id}},
    )
    item = response.get("Item")
    return item["status"]["S"] if item else None


def collect_alerts(sqs, queue_url: str, expected: int, timeout_seconds: int) -> list[dict]:
    deadline = time.monotonic() + timeout_seconds
    alerts: list[dict] = []
    while time.monotonic() < deadline and len(alerts) < expected:
        response = sqs.receive_message(
            QueueUrl=queue_url,
            MaxNumberOfMessages=10,
            WaitTimeSeconds=1,
        )
        for message in response.get("Messages", []):
            sqs.delete_message(QueueUrl=queue_url, ReceiptHandle=message["ReceiptHandle"])
            alert = parse_alert(message["Body"])
            if alert is not None:
                alerts.append(alert)
    return alerts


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


def await_cloudwatch_events(logs, log_group: str, traces: dict[str, str], timeout_seconds: int) -> None:
    expected = set(traces.values())
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        response = logs.filter_log_events(
            logGroupName=log_group,
            startTime=int((time.time() - 300) * 1000),
            limit=10_000,
        )
        found_events: dict[str, set[str]] = {}
        for event in response.get("events", []):
            try:
                payload = json.loads(event["message"])
            except (KeyError, json.JSONDecodeError):
                continue
            trace_id = payload.get("traceId")
            event_name = payload.get("event")
            if trace_id in expected and event_name in {
                "TRANSACTION_ACCEPTED",
                "TRANSACTION_PROCESSED",
                "FRAUD_ALERT",
            }:
                found_events.setdefault(trace_id, set()).add(event_name)
        if all(
            ("TRANSACTION_ACCEPTED" in found_events.get(trace, set()))
            and (
                "TRANSACTION_PROCESSED" in found_events.get(trace, set())
                or "FRAUD_ALERT" in found_events.get(trace, set())
            )
            for trace in expected
        ):
            return
        time.sleep(1)
    raise SystemExit("Timed out waiting for correlated CloudWatch log events")


if __name__ == "__main__":
    main()
