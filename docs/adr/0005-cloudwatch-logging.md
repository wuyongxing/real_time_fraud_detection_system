# ADR-0005: Structured logs shipped directly to CloudWatch Logs

- Status: Accepted
- Date: 2026-12-15

## Context

The brief asks for distributed logging using a cloud-native service. Logs must
be correlatable across the HTTP API and the asynchronous worker, and the
logging integration must be testable.

## Decision

Emit JSON logs with a top-level `event` field and correlation fields. Ship
them asynchronously from a Logback appender to CloudWatch Logs, using one
CloudWatch stream per process. Keep the console appender active. Propagate the
correlation ID through SQS message attributes.

## Consequences

- The logging integration is visible in code and can be exercised against a
  local AWS emulator in integration tests.
- The service needs CloudWatch Logs permissions in each IRSA role.
- The appender buffers events in memory under backpressure. At this project's
  scale it is simple and self-contained; a high-volume production deployment
  may prefer a node-level Fluent Bit or ADOT pipeline.
- CloudWatch metric filters use the top-level `event` field.
