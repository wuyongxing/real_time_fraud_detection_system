#!/usr/bin/env bash
set -euo pipefail

if [[ "${CONFIRM_NODE_FAILURE:-}" != "YES" ]]; then
  echo "This script terminates an EC2 worker node after a short disruption." >&2
  echo "Set CONFIRM_NODE_FAILURE=YES and run it in a non-production cluster." >&2
  exit 2
fi

NAMESPACE="${NAMESPACE:-fraud-detection}"
RELEASE="${RELEASE:-fraud-detection}"
REGION="${AWS_REGION:-$(aws configure get region)}"

if [[ -z "$REGION" ]]; then
  echo "AWS_REGION is not set." >&2
  exit 1
fi

NODE_NAME="$(kubectl -n "$NAMESPACE" get pods \
  -l "app.kubernetes.io/instance=${RELEASE},app.kubernetes.io/component=worker" \
  --field-selector=status.phase=Running \
  -o jsonpath='{.items[0].spec.nodeName}')"

if [[ -z "$NODE_NAME" ]]; then
  echo "No running worker pod found in namespace ${NAMESPACE}." >&2
  exit 1
fi

PROVIDER_ID="$(kubectl get node "$NODE_NAME" -o jsonpath='{.spec.providerID}')"
INSTANCE_ID="${PROVIDER_ID##*/}"
ORIGINAL_NODE_NAME="$NODE_NAME"

if [[ -z "$INSTANCE_ID" || "$INSTANCE_ID" != i-* ]]; then
  echo "Could not extract an EC2 instance ID from provider ID '${PROVIDER_ID}'." >&2
  exit 1
fi

echo "Terminating node ${NODE_NAME} (${INSTANCE_ID}) in region ${REGION}."
aws ec2 terminate-instances --region "$REGION" --instance-ids "$INSTANCE_ID"

echo "Waiting for the managed node group to replace the node and for the worker replicas to recover."
DEADLINE=$((SECONDS + 900))
while (( SECONDS < DEADLINE )); do
  READY_NODES="$(kubectl get nodes --no-headers 2>/dev/null | awk '$2 == "Ready" {count++} END {print count + 0}')"
  READY_WORKERS="$(kubectl -n "$NAMESPACE" get pods \
    -l "app.kubernetes.io/instance=${RELEASE},app.kubernetes.io/component=worker" \
    --field-selector=status.phase=Running \
    --no-headers 2>/dev/null | wc -l | tr -d ' ')"
  ORIGINAL_NODE_READY="$(kubectl get node "$ORIGINAL_NODE_NAME" \
    -o jsonpath='{.status.conditions[?(@.type=="Ready")].status}' 2>/dev/null || true)"
  if (( READY_WORKERS >= 2 && READY_NODES >= 2 )) && [[ "$ORIGINAL_NODE_READY" != "True" ]]; then
    echo "Node replacement complete: ${READY_WORKERS} running worker pods, ${READY_NODES} Ready nodes."
    kubectl -n "$NAMESPACE" get pods -o wide
    kubectl get nodes -o wide
    exit 0
  fi
  sleep 5
done

echo "Timed out waiting for worker capacity. Check the EKS managed node group and pod events." >&2
exit 1
