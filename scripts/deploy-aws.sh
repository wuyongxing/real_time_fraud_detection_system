#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

for command in terraform aws helm kubectl docker; do
  if ! command -v "$command" >/dev/null 2>&1; then
    echo "Required command not found: $command" >&2
    exit 1
  fi
done

TF_DIR="$ROOT_DIR/infra/terraform"

if [[ "${RUN_TERRAFORM_APPLY:-false}" == "true" ]]; then
  terraform -chdir="$TF_DIR" init
  terraform -chdir="$TF_DIR" apply
fi

REGION="$(terraform -chdir="$TF_DIR" output -raw aws_region)"
CLUSTER_NAME="$(terraform -chdir="$TF_DIR" output -raw cluster_name)"
NAMESPACE="$(terraform -chdir="$TF_DIR" output -raw kubernetes_namespace)"
REPOSITORY_URL="$(terraform -chdir="$TF_DIR" output -raw ecr_repository_url)"
SQS_QUEUE_URL="$(terraform -chdir="$TF_DIR" output -raw sqs_queue_url)"
SNS_TOPIC_ARN="$(terraform -chdir="$TF_DIR" output -raw sns_topic_arn)"
IDEMPOTENCY_TABLE="$(terraform -chdir="$TF_DIR" output -raw idempotency_table_name)"
LOG_GROUP="$(terraform -chdir="$TF_DIR" output -raw cloudwatch_log_group)"
API_ROLE_ARN="$(terraform -chdir="$TF_DIR" output -raw api_role_arn)"
WORKER_ROLE_ARN="$(terraform -chdir="$TF_DIR" output -raw worker_role_arn)"

IMAGE_TAG="${IMAGE_TAG:-$(git rev-parse --short HEAD 2>/dev/null || date +%Y%m%d%H%M%S)}"
ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
REGISTRY="${ACCOUNT_ID}.dkr.ecr.${REGION}.amazonaws.com"

if [[ "${SKIP_BUILD:-false}" != "true" ]]; then
  aws ecr get-login-password --region "$REGION" \
    | docker login --username AWS --password-stdin "$REGISTRY"
  docker build --platform linux/amd64 -t "${REPOSITORY_URL}:${IMAGE_TAG}" .
  docker push "${REPOSITORY_URL}:${IMAGE_TAG}"
fi

aws eks update-kubeconfig --region "$REGION" --name "$CLUSTER_NAME"

helm repo add metrics-server https://kubernetes-sigs.github.io/metrics-server/ >/dev/null 2>&1 || true
helm repo update metrics-server >/dev/null
helm upgrade --install metrics-server metrics-server/metrics-server \
  --namespace kube-system \
  --set 'args[0]=--kubelet-insecure-tls' \
  --wait --timeout 5m

helm upgrade --install fraud-detection "$ROOT_DIR/deploy/helm/fraud-detection" \
  --namespace "$NAMESPACE" \
  --create-namespace \
  --set-string image.repository="$REPOSITORY_URL" \
  --set-string image.tag="$IMAGE_TAG" \
  --set-string aws.region="$REGION" \
  --set-string aws.sqsQueueUrl="$SQS_QUEUE_URL" \
  --set-string aws.snsTopicArn="$SNS_TOPIC_ARN" \
  --set-string aws.idempotencyTableName="$IDEMPOTENCY_TABLE" \
  --set-string aws.cloudWatchLogGroup="$LOG_GROUP" \
  --set-string serviceAccounts.api.roleArn="$API_ROLE_ARN" \
  --set-string serviceAccounts.worker.roleArn="$WORKER_ROLE_ARN" \
  --wait --timeout 10m

kubectl -n "$NAMESPACE" get deployments,pods,hpa,pdb,services
echo
echo "Access the API with:"
echo "  kubectl -n $NAMESPACE port-forward svc/fraud-detection-api 8080:80"
