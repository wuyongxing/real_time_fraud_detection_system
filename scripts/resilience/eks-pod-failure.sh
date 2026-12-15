#!/usr/bin/env bash
set -euo pipefail

NAMESPACE="${NAMESPACE:-fraud-detection}"
RELEASE="${RELEASE:-fraud-detection}"
COMPONENT="${1:-worker}"

case "$COMPONENT" in
  api|worker) ;;
  *)
    echo "Usage: $0 [api|worker]" >&2
    exit 2
    ;;
esac

POD_NAME="$(kubectl -n "$NAMESPACE" get pods \
  -l "app.kubernetes.io/instance=${RELEASE},app.kubernetes.io/component=${COMPONENT}" \
  --field-selector=status.phase=Running \
  -o jsonpath='{.items[0].metadata.name}')"

if [[ -z "$POD_NAME" ]]; then
  echo "No running ${COMPONENT} pod found in namespace ${NAMESPACE}." >&2
  exit 1
fi

echo "Deleting ${COMPONENT} pod ${POD_NAME} in namespace ${NAMESPACE}."
kubectl -n "$NAMESPACE" delete pod "$POD_NAME" --wait=false

echo "Waiting for the replacement rollout."
kubectl -n "$NAMESPACE" rollout status "deployment/${RELEASE}-${COMPONENT}" --timeout=300s

kubectl -n "$NAMESPACE" get pods -l "app.kubernetes.io/instance=${RELEASE},app.kubernetes.io/component=${COMPONENT}" -o wide
kubectl -n "$NAMESPACE" get hpa "${RELEASE}-${COMPONENT}"
