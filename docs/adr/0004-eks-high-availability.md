# ADR-0004: EKS high availability with separated workloads

- Status: Accepted
- Date: 2026-12-15

## Context

The API and the worker have different scaling triggers and failure modes. The
brief asks for Deployment, Service, HPA, and recovery from pod and node
failures.

## Decision

Build one image with runtime role flags and run it as two Deployments. Each
Deployment has at least two replicas, probes, topology spread across zones and
hosts, a PodDisruptionBudget, and an HPA on CPU utilization. The API is exposed
through a Service. Terraform creates a two-AZ VPC, a managed EKS node group,
and two IRSA roles.

## Consequences

- API latency and worker backlog can scale independently.
- The shared image must keep both role-specific component sets conditional at
  startup.
- Worker pods use several concurrent SQS polling loops so that a single pod can
  overlap network waits; HPA scales the number of pods.
- HPA on CPU is simple but reacts more slowly to queue depth than a dedicated
  queue metric. Adding KEDA with an SQS scaler is a compatible follow-up; its
  ScaledObject creates an HPA.
- PodDisruptionBudgets protect voluntary disruptions only. Node loss is handled
  by replica count, zone spread, and EKS node replacement.
