# ADR-0001: Asynchronous transaction processing with SQS

- Status: Accepted
- Date: 2026-12-15

## Context

The ingestion API must accept transaction bursts without coupling request
latency to rule evaluation and alert delivery. The project brief explicitly
calls for a managed message queue.

## Decision

The API validates an HTTP request, sends the transaction to an SQS Standard
queue, and returns `202 Accepted`. A separate worker Deployment consumes the
queue using long polling and processes one message at a time. Failures leave
the message for redelivery; a redrive policy moves poison messages to a
dead-letter queue.

## Consequences

- Ingestion latency is independent of detection and alert delivery.
- The system is at-least-once, not exactly-once. Idempotency is handled
  explicitly by the worker (ADR-0003).
- SQS Standard does not preserve ordering. The current rules depend only on a
  single transaction, so ordering is not required.
- Clients can observe a valid `202` before the fraud decision is available;
  notifications are delivered through logs and SNS.
