# Specification: Durable Replay IDs

## Goal
Make subscriptions resume from where they left off after an application restart, not only after a
dropped stream. The design and its reasons are in
[ADR 0001](../../../docs/adr/0001-durable-replay-ids.md).

## Requirements
- A public `ReplayIdStore` interface keyed by `(subscriber-id, topic)`, with an in-memory default and
  an auto-configured JDBC implementation.
- The position is saved after each handled batch and after each keepalive response.
- A rejected replay ID falls back according to `subscribe.on-invalid-replay-id`
  (`EARLIEST` by default, `LATEST`, or `FAIL`).
- A failed load is treated as a failed connect; a failed save is logged and consumption continues.
- A `SubscriptionLeadership` interface, checked before connecting, with an always-leader default.
- Health details per topic: state, last save time, last save error, replay gap.
- README documents at-least-once delivery, idempotent handlers, the single-subscriber rule, the
  JDBC setup and DDL, and a Redis store example.

## Success Criteria
- With the JDBC store, a subscription restarted against the same database resumes after the last
  saved position (verified with the in-process fake Pub/Sub server and H2).
- A quiet topic's stored position advances on keepalives.
- A rejected replay ID never silently resumes from `LATEST` unless configured to.
- A store that throws on load never causes a subscription to start from `initial-replay`.
- All existing tests still pass.
