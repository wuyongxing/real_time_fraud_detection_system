# ADR-0002: Pure Java explainable rules

- Status: Accepted
- Date: 2026-12-15

## Context

The brief asks for a simple rule-based mechanism and examples such as amount
thresholds and suspicious accounts. The detection logic should be testable
without network infrastructure and should explain why a transaction was
flagged.

## Decision

Implement the rules in a dependency-free `fraud-domain` Maven module. The
`RuleEngine` evaluates a list of `FraudRule` implementations and returns all
matches with rule IDs and reasons. Configuration is injected from Spring
properties, sourced from a ConfigMap in Kubernetes.

## Consequences

- Unit tests are fast and do not require AWS or a Spring context.
- New rules implement one interface and are registered as beans.
- Rule changes require a configuration rollout; the current scope does not
  include a rule-authoring API or hot reload.
- There is no model training, drift monitoring, or probabilistic score.
