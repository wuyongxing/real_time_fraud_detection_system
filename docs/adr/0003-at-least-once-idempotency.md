# ADR-0003: At-least-once processing with lease-based idempotency

- Status: Accepted
- Date: 2026-12-15

## Context

SQS Standard can deliver a message more than once, and a worker can crash
between receiving a message and deleting it. Re-evaluating a rule is harmless,
but publishing the same alert twice is undesirable.

## Decision

Use a DynamoDB table keyed by `transaction_id`. A worker must acquire a
conditional claim with a unique claim token and a lease before evaluating.
Successful processing changes the item to `PROCESSED` only when the token
still matches. Failures change it to `FAILED`, making it claimable again. A TTL
removes old records.

## Consequences

- Concurrent duplicate deliveries and completed duplicates are normally
  suppressed.
- The design does not provide exactly-once side effects. If SNS accepts an
  alert and the process fails before finalizing DynamoDB, a retry may republish
  the same alert. Consumers should treat the transaction ID as the
  deduplication key.
- The lease is 20 seconds and must remain below the queue's 30-second
  visibility timeout. A crashed worker's message is redelivered after the
  visibility timeout, when the claim is already reclaimable. If a processing
  attempt is unusually slow and outlives the lease, a concurrent retry can
  produce a duplicate alert; consumers should use the transaction ID key.
