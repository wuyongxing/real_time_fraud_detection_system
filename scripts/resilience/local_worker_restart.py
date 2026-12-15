#!/usr/bin/env python3
"""Local worker crash/restart test.

Starts the API and worker as separate Java processes, sends a burst of
transactions, force-kills the worker, restarts it, and verifies that every
submitted transaction was processed and that fraud alerts are neither lost nor
duplicated.
"""

from __future__ import annotations

import json
import os
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

import boto3


def main() -> None:
    root = Path(__file__).resolve().parents[2]
    jar = root / "fraud-service" / "target" / "fraud-service-1.0.0.jar"
    if not jar.is_file():
        raise SystemExit("Build the service first: ./mvnw -pl fraud-service -am package -DskipTests")

    required = [
        "AWS_REGION",
        "AWS_ENDPOINT_URL",
        "SQS_QUEUE_URL",
        "SQS_DLQ_URL",
        "IDEMPOTENCY_TABLE_NAME",
        "LOCAL_ALERT_QUEUE_URL",
    ]
    missing = [name for name in required if not os.environ.get(name)]
    if missing:
        raise SystemExit(
            "Missing environment variables: " + ", ".join(missing)
            + ". Run scripts/local-aws-up.sh and source .local/env.sh first."
        )

    region = os.environ["AWS_REGION"]
    endpoint = os.environ["AWS_ENDPOINT_URL"]
    table_name = os.environ["IDEMPOTENCY_TABLE_NAME"]
    alert_queue_url = os.environ["LOCAL_ALERT_QUEUE_URL"]

    dynamodb = boto3.client("dynamodb", region_name=region, endpoint_url=endpoint)
    sqs = boto3.client("sqs", region_name=region, endpoint_url=endpoint)

    transaction_count = int(os.environ.get("RESILIENCE_TRANSACTIONS", "100"))
    fraud_ratio = float(os.environ.get("RESILIENCE_FRAUD_RATIO", "0.2"))
    send_rate = float(os.environ.get("RESILIENCE_RATE", "25"))
    api_port = int(os.environ.get("RESILIENCE_API_PORT", "8080"))
    worker_port = int(os.environ.get("RESILIENCE_WORKER_PORT", "8081"))
    base_url = f"http://127.0.0.1:{api_port}"
    run_id = uuid.uuid4().hex[:8]
    prefix = f"resilience-{run_id}"

    log_dir = root / ".local"
    log_dir.mkdir(parents=True, exist_ok=True)
    java = os.environ.get("JAVA_CMD", "java")
    java_env = os.environ.copy()

    api_process: subprocess.Popen | None = None
    worker_process: subprocess.Popen | None = None
    api_log = None
    worker_log = None
    try:
        drain_queue(sqs, alert_queue_url)

        api_log = open(log_dir / "resilience-api.log", "w", encoding="utf-8")
        api_env = java_env.copy()
        api_env.update(
            API_ENABLED="true",
            WORKER_ENABLED="false",
            SERVER_PORT=str(api_port),
        )
        api_process = subprocess.Popen(
            [java, "-jar", str(jar)],
            cwd=root,
            env=api_env,
            stdout=api_log,
            stderr=subprocess.STDOUT,
        )
        wait_for_health(api_port, "API", api_process, log_dir / "resilience-api.log")

        worker_log = open(log_dir / "resilience-worker.log", "w", encoding="utf-8")
        worker_process = start_worker(jar, java_env, worker_port, worker_log, root)
        wait_for_health(worker_port, "worker", worker_process, log_dir / "resilience-worker.log")

        cases = build_cases(prefix, transaction_count, fraud_ratio)
        expected_fraud = {case["transactionId"] for case in cases if case["isFraud"]}
        sender_result: dict[str, int] = {}
        sender_error: list[BaseException] = []

        def send_all() -> None:
            try:
                sender_result.update(send_cases(base_url, cases, send_rate))
            except BaseException as exception:  # noqa: BLE001
                sender_error.append(exception)

        sender = threading.Thread(target=send_all, name="resilience-sender", daemon=True)
        sender.start()

        time.sleep(1.5)
        kill_time = datetime.now(timezone.utc)
        worker_process.kill()
        worker_process.wait(timeout=10)

        time.sleep(2)
        worker_process = start_worker(jar, java_env, worker_port, worker_log, root)
        restart_time = datetime.now(timezone.utc)
        wait_for_health(worker_port, "restarted worker", worker_process, log_dir / "resilience-worker.log")
        recovery_seconds = (datetime.now(timezone.utc) - kill_time).total_seconds()

        sender.join()
        if sender_error:
            raise sender_error[0]

        deadline = time.monotonic() + int(os.environ.get("RESILIENCE_TIMEOUT_SECONDS", "180"))
        processed = processed_count(dynamodb, table_name, prefix)
        while processed < transaction_count and time.monotonic() < deadline:
            time.sleep(1)
            processed = processed_count(dynamodb, table_name, prefix)

        time.sleep(3)
        alerts = drain_alerts(sqs, alert_queue_url)
        alert_ids = [alert.get("transactionId") for alert in alerts if alert]
        duplicate_alerts = {
            transaction_id: alert_ids.count(transaction_id)
            for transaction_id in set(alert_ids)
            if alert_ids.count(transaction_id) > 1
        }
        clean_alert_ids = sorted(set(alert_ids) - expected_fraud)
        missing_alerts = sorted(expected_fraud - set(alert_ids))
        missing_processed = transaction_count - processed
        dlq_visible = int(dlq_count(sqs))

        result = {
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "runId": run_id,
            "workerKilledAt": kill_time.isoformat(),
            "workerRestartedAt": restart_time.isoformat(),
            "workerRecoverySeconds": round(recovery_seconds, 2),
            "transactionsSubmitted": transaction_count,
            "httpAccepted": sender_result.get("accepted", 0),
            "httpFailed": sender_result.get("failed", 0),
            "transactionsProcessed": processed,
            "missingTransactions": missing_processed,
            "expectedFraudAlerts": len(expected_fraud),
            "alertsReceived": len(alert_ids),
            "missingAlertIds": missing_alerts,
            "unexpectedAlertIds": clean_alert_ids,
            "duplicateAlerts": duplicate_alerts,
            "dlqMessages": dlq_visible,
            "ok": (
                processed == transaction_count
                and sender_result.get("failed", 0) == 0
                and not missing_alerts
                and not clean_alert_ids
                and not duplicate_alerts
                and dlq_visible == 0
            ),
        }
        result_path = log_dir / "resilience-result.json"
        result_path.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")

        print(f"Submitted:             {transaction_count}")
        print(f"HTTP accepted:         {sender_result.get('accepted', 0)}")
        print(f"Processed:             {processed}")
        print(f"Expected fraud alerts: {len(expected_fraud)}")
        print(f"Alerts received:       {len(alert_ids)}")
        print(f"Missing alert IDs:     {len(missing_alerts)}")
        print(f"Unexpected alert IDs:  {len(clean_alert_ids)}")
        print(f"Duplicate alerts:      {len(duplicate_alerts)}")
        print(f"DLQ messages:          {dlq_visible}")
        print(f"Worker recovery time:  {recovery_seconds:.2f} s")
        print(f"Result file:           {result_path}")

        if not result["ok"]:
            raise SystemExit("Local worker restart resilience test failed")
    finally:
        for process in (worker_process, api_process):
            if process is None:
                continue
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=35)
                except subprocess.TimeoutExpired:
                    process.kill()
        if worker_log is not None:
            worker_log.close()
        if api_log is not None:
            api_log.close()


def start_worker(jar, base_env, port, log_file, root) -> subprocess.Popen:
    env = base_env.copy()
    env.update(
        API_ENABLED="false",
        WORKER_ENABLED="true",
        SERVER_PORT=str(port),
    )
    process = subprocess.Popen(
        [env.get("JAVA_CMD", "java"), "-jar", str(jar)],
        cwd=root,
        env=env,
        stdout=log_file,
        stderr=subprocess.STDOUT,
    )
    return process


def wait_for_health(port: int, name: str, process, log_path: Path) -> None:
    deadline = time.monotonic() + 90
    url = f"http://127.0.0.1:{port}/actuator/health/readiness"
    last_error = None
    while time.monotonic() < deadline:
        if process.poll() is not None:
            tail = log_path.read_text(encoding="utf-8", errors="replace")[-4000:]
            raise SystemExit(f"{name} exited before becoming ready:\n{tail}")
        try:
            with urllib.request.urlopen(url, timeout=2) as response:
                if response.status == 200:
                    return
        except Exception as exception:  # noqa: BLE001
            last_error = exception
        time.sleep(0.5)
    raise SystemExit(f"{name} did not become ready: {last_error}")


def build_cases(prefix: str, count: int, fraud_ratio: float) -> list[dict]:
    cases = []
    for index in range(count):
        is_fraud = ((index + 1) / count) <= fraud_ratio
        cases.append(
            {
                "transactionId": f"{prefix}-{index:04d}",
                "accountId": "acct-suspicious-001" if is_fraud and index % 2 == 0 else "acct-resilience",
                "amount": 15000.00 if is_fraud and index % 2 == 1 else 125.00,
                "isFraud": is_fraud,
            }
        )
    return cases


def send_cases(base_url: str, cases: list[dict], rate: float) -> dict[str, int]:
    accepted = 0
    failed = 0
    interval = 1.0 / rate if rate > 0 else 0
    lock = threading.Lock()
    next_send = time.monotonic()

    def send(case: dict) -> bool:
        payload = {
            "transactionId": case["transactionId"],
            "accountId": case["accountId"],
            "amount": case["amount"],
            "currency": "USD",
            "merchantId": "merchant-resilience",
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
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                return response.status == 202
        except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError):
            return False

    with ThreadPoolExecutor(max_workers=max(4, min(32, int(rate)))) as executor:
        futures = []
        for case in cases:
            now = time.monotonic()
            with lock:
                if now < next_send:
                    wait = next_send - now
                else:
                    wait = 0
                    next_send = now
                next_send += interval
            if wait:
                time.sleep(wait)
            futures.append(executor.submit(send, case))
        for future in futures:
            if future.result():
                accepted += 1
            else:
                failed += 1
    return {"accepted": accepted, "failed": failed}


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


def dlq_count(sqs) -> int:
    response = sqs.get_queue_attributes(
        QueueUrl=os.environ["SQS_DLQ_URL"],
        AttributeNames=["ApproximateNumberOfMessages"],
    )
    return int(response["Attributes"].get("ApproximateNumberOfMessages", "0"))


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


def drain_alerts(sqs, queue_url: str, quiet_seconds: int = 3) -> list[dict]:
    messages = []
    quiet_polls = 0
    while True:
        response = sqs.receive_message(
            QueueUrl=queue_url,
            MaxNumberOfMessages=10,
            WaitTimeSeconds=1,
            VisibilityTimeout=1,
        )
        batch = response.get("Messages", [])
        if not batch:
            quiet_polls += 1
            if quiet_polls >= quiet_seconds:
                break
            continue
        quiet_polls = 0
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
            return json.loads(envelope.get("Message", "{}"))
        except json.JSONDecodeError:
            return None
    if envelope.get("Type") == "SubscriptionConfirmation":
        return None
    return envelope


if __name__ == "__main__":
    main()
