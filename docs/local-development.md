# Local Development

The local environment replaces AWS with Moto. The application still uses the
AWS SDK v2, SQS APIs, SNS APIs, DynamoDB APIs, and CloudWatch Logs APIs, which
keeps the local path close to the deployed path.

## Setup

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements-dev.txt
```

The development dependencies are `boto3` and `moto[server]`.

## Provision Resources

```bash
./scripts/local-aws-up.sh
```

This starts Moto on `http://127.0.0.1:5000` and creates:

| Resource | Name / value |
|---|---|
| Transaction queue | `fraud-transactions-local` |
| Dead-letter queue | `fraud-transactions-local-dlq` |
| Alert topic | `fraud-alerts-local` |
| Alert subscriber queue | `fraud-alerts-local-subscriber` |
| Idempotency table | `fraud-processed-transactions-local` |
| CloudWatch log group | `/fraud-detection/local/app` |

The script writes `.local/env.sh`. Load it into the current shell:

```bash
source .local/env.sh
```

Reset local state and empty the queues:

```bash
./scripts/local-aws-up.sh --reset
```

## Run the Processes

The one-command demo builds the service, starts both processes, sends test
transactions, verifies alerts and logs, and shuts the processes down:

```bash
./scripts/local/demo.sh
```

For manual testing, run the processes in separate terminals:

```bash
# Terminal 1
source .local/env.sh
./scripts/local/start-api.sh

# Terminal 2
source .local/env.sh
./scripts/local/start-worker.sh
```

The API listens on `http://127.0.0.1:8080`; the worker's actuator endpoint is
on port 8081. Both roles share the same image and configuration, and the
role flags select which component is active.

## Local Rule Override

The provisioning script writes `.local/application.yml`, which adds
`acct-suspicious-001` to the suspicious-account list. The environment variable
`SPRING_CONFIG_ADDITIONAL_LOCATION` points Spring Boot at that directory. This
is how the local demo exercises both rules without baking demo data into the
production defaults.

## Local SNS Delivery

SNS delivers alert messages to the `fraud-alerts-local-subscriber` queue. The
local demo uses this queue to verify alerts. To inspect it manually, use the
AWS CLI with the Moto endpoint, or use boto3:

```bash
source .local/env.sh
python - <<'PY'
import boto3, os
sqs = boto3.client("sqs", endpoint_url=os.environ["AWS_ENDPOINT_URL"], region_name=os.environ["AWS_REGION"])
print(sqs.receive_message(QueueUrl=os.environ["LOCAL_ALERT_QUEUE_URL"], WaitTimeSeconds=1))
PY
```

## Integration Tests

```bash
./scripts/run-integration-tests.sh
```

The script starts or reuses Moto, resets state, runs the unit tests and the
integration tests, and produces coverage reports.

## Shutdown

```bash
./scripts/local/moto-down.sh
```

The application processes started by the demo are stopped automatically. If
you start them manually, stop them with Ctrl-C and `SIGTERM`, which triggers the
worker's graceful shutdown path.
