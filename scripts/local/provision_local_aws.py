#!/usr/bin/env python3
"""Provision the local AWS resources used by the application and tests.

The script talks to Moto, a lightweight local AWS emulator. Resource names and
environment variables are deterministic so the same shell environment can be
used by both the application and the Maven integration tests.
"""

from __future__ import annotations

import argparse
import json
import os
import time
from pathlib import Path

import boto3
from botocore.exceptions import ClientError


REGION = "us-east-1"
QUEUE_NAME = "fraud-transactions-local"
DLQ_NAME = "fraud-transactions-local-dlq"
TOPIC_NAME = "fraud-alerts-local"
ALERT_QUEUE_NAME = "fraud-alerts-local-subscriber"
TABLE_NAME = "fraud-processed-transactions-local"
LOG_GROUP = "/fraud-detection/local/app"
LOG_RETENTION_DAYS = 7


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--endpoint-url",
        default=os.environ.get("AWS_ENDPOINT_URL", "http://127.0.0.1:5000"),
        help="Moto endpoint URL (default: http://127.0.0.1:5000)",
    )
    parser.add_argument(
        "--env-file",
        default=".local/env.sh",
        help="Shell file to write with exports for local runs",
    )
    parser.add_argument(
        "--reset",
        action="store_true",
        help="Purge queues, reset the idempotency table, and recreate the log group",
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    root = Path(__file__).resolve().parents[2]
    env_file = Path(args.env_file)
    if not env_file.is_absolute():
        env_file = root / env_file

    session = boto3.Session(
        aws_access_key_id="test",
        aws_secret_access_key="test",
        region_name=REGION,
    )
    kwargs = {"endpoint_url": args.endpoint_url}
    sqs = session.client("sqs", **kwargs)
    sns = session.client("sns", **kwargs)
    dynamodb = session.client("dynamodb", **kwargs)
    logs = session.client("logs", **kwargs)

    if args.reset:
        reset_resources(sqs, dynamodb, logs)

    dlq_url, dlq_arn = ensure_queue(
        sqs,
        DLQ_NAME,
        visibility_timeout=30,
        retention_seconds=1_209_600,
    )
    queue_url, queue_arn = ensure_queue(
        sqs,
        QUEUE_NAME,
        visibility_timeout=30,
        retention_seconds=345_600,
        redrive_policy={
            "deadLetterTargetArn": dlq_arn,
            "maxReceiveCount": 5,
        },
    )
    alert_queue_url, alert_queue_arn = ensure_queue(
        sqs,
        ALERT_QUEUE_NAME,
        visibility_timeout=30,
        retention_seconds=345_600,
    )
    topic_arn = ensure_topic(sns, TOPIC_NAME)
    ensure_subscription(sns, sqs, topic_arn, alert_queue_url, alert_queue_arn)
    ensure_table(dynamodb)
    ensure_log_group(logs)

    local_config = root / ".local" / "application.yml"
    local_config.write_text(
        "fraud:\n"
        "  rules:\n"
        "    suspicious-accounts:\n"
        "      - acct-suspicious-001\n",
        encoding="utf-8",
    )

    env_values = {
        "AWS_ENDPOINT_URL": args.endpoint_url,
        "AWS_REGION": REGION,
        "AWS_DEFAULT_REGION": REGION,
        "AWS_ACCESS_KEY_ID": "test",
        "AWS_SECRET_ACCESS_KEY": "test",
        "AWS_EC2_METADATA_DISABLED": "true",
        "SQS_QUEUE_URL": queue_url,
        "SQS_DLQ_URL": dlq_url,
        "SNS_TOPIC_ARN": topic_arn,
        "IDEMPOTENCY_TABLE_NAME": TABLE_NAME,
        "CLOUDWATCH_LOG_GROUP": LOG_GROUP,
        "CLOUDWATCH_LOG_STREAM_PREFIX": "fraud-detection-local",
        "LOCAL_ALERT_QUEUE_URL": alert_queue_url,
        "SPRING_CONFIG_ADDITIONAL_LOCATION": f"file:{root / '.local'}/",
        "API_ENABLED": "true",
        "WORKER_ENABLED": "false",
    }
    env_file.parent.mkdir(parents=True, exist_ok=True)
    env_file.write_text(
        "".join(f"export {key}='{shell_escape(value)}'\n" for key, value in env_values.items()),
        encoding="utf-8",
    )
    os.chmod(env_file, 0o600)

    print("Local AWS resources:")
    print(f"  SQS queue:        {queue_url}")
    print(f"  SQS DLQ:          {dlq_url}")
    print(f"  SNS topic:        {topic_arn}")
    print(f"  Alert queue:      {alert_queue_url}")
    print(f"  DynamoDB table:   {TABLE_NAME}")
    print(f"  CloudWatch group: {LOG_GROUP}")
    print(f"Environment file:   {env_file}")


def reset_resources(sqs, dynamodb, logs) -> None:
    for queue_name in (QUEUE_NAME, ALERT_QUEUE_NAME):
        try:
            url = sqs.get_queue_url(QueueName=queue_name)["QueueUrl"]
            drain_queue(sqs, url)
        except ClientError:
            pass

    try:
        dynamodb.delete_table(TableName=TABLE_NAME)
        wait_until(lambda: table_missing(dynamodb), timeout_seconds=30)
    except ClientError:
        pass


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

    try:
        logs.delete_log_group(logGroupName=LOG_GROUP)
    except ClientError:
        pass


def ensure_queue(
    sqs,
    name: str,
    *,
    visibility_timeout: int,
    retention_seconds: int,
    redrive_policy: dict | None = None,
) -> tuple[str, str]:
    attributes = {
        "VisibilityTimeout": str(visibility_timeout),
        "MessageRetentionPeriod": str(retention_seconds),
    }
    if redrive_policy:
        attributes["RedrivePolicy"] = json.dumps(redrive_policy, separators=(",", ":"))

    try:
        queue_url = sqs.get_queue_url(QueueName=name)["QueueUrl"]
        sqs.set_queue_attributes(QueueUrl=queue_url, Attributes=attributes)
    except ClientError:
        queue_url = sqs.create_queue(QueueName=name, Attributes=attributes)["QueueUrl"]
    queue_arn = sqs.get_queue_attributes(
        QueueUrl=queue_url,
        AttributeNames=["QueueArn"],
    )["Attributes"]["QueueArn"]
    return queue_url, queue_arn


def ensure_topic(sns, name: str) -> str:
    return sns.create_topic(Name=name)["TopicArn"]


def ensure_subscription(sns, sqs, topic_arn: str, queue_url: str, queue_arn: str) -> None:
    policy = {
        "Version": "2012-10-17",
        "Statement": [
            {
                "Effect": "Allow",
                "Principal": {"Service": "sns.amazonaws.com"},
                "Action": "sqs:SendMessage",
                "Resource": queue_arn,
                "Condition": {"ArnEquals": {"aws:SourceArn": topic_arn}},
            }
        ],
    }
    sqs.set_queue_attributes(
        QueueUrl=queue_url,
        Attributes={"Policy": json.dumps(policy)},
    )

    subscriptions = sns.list_subscriptions_by_topic(TopicArn=topic_arn).get("Subscriptions", [])
    if any(subscription.get("Endpoint") == queue_arn for subscription in subscriptions):
        return
    sns.subscribe(
        TopicArn=topic_arn,
        Protocol="sqs",
        Endpoint=queue_arn,
        ReturnSubscriptionArn=True,
    )


def ensure_table(dynamodb) -> None:
    try:
        dynamodb.describe_table(TableName=TABLE_NAME)
    except ClientError:
        dynamodb.create_table(
            TableName=TABLE_NAME,
            AttributeDefinitions=[{"AttributeName": "transaction_id", "AttributeType": "S"}],
            KeySchema=[{"AttributeName": "transaction_id", "KeyType": "HASH"}],
            BillingMode="PAY_PER_REQUEST",
        )
        wait_until(lambda: table_active(dynamodb), timeout_seconds=30)
    try:
        dynamodb.update_time_to_live(
            TableName=TABLE_NAME,
            TimeToLiveSpecification={"Enabled": True, "AttributeName": "expires_at"},
        )
    except ClientError:
        # Moto and some older API versions may report the TTL as already enabled.
        pass


def ensure_log_group(logs) -> None:
    try:
        logs.create_log_group(logGroupName=LOG_GROUP)
    except ClientError as exception:
        if exception.response.get("Error", {}).get("Code") != "ResourceAlreadyExistsException":
            raise
    logs.put_retention_policy(
        logGroupName=LOG_GROUP,
        retentionInDays=LOG_RETENTION_DAYS,
    )


def table_missing(dynamodb) -> bool:
    try:
        dynamodb.describe_table(TableName=TABLE_NAME)
        return False
    except ClientError:
        return True


def table_active(dynamodb) -> bool:
    try:
        return dynamodb.describe_table(TableName=TABLE_NAME)["Table"]["TableStatus"] == "ACTIVE"
    except ClientError:
        return False


def wait_until(predicate, timeout_seconds: float) -> None:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.5)
    raise TimeoutError("Timed out waiting for a local AWS resource")


def shell_escape(value: str) -> str:
    return value.replace("'", "'\"'\"'")


if __name__ == "__main__":
    main()
