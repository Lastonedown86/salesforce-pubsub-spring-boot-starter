# Plan: Durable Replay IDs

Design: [ADR 0001](../../../docs/adr/0001-durable-replay-ids.md). Each task follows the red/green
cycle in `conductor/workflow.md`: write the failing test first.

## Phase 1: Store interface and in-memory default
- [ ] Task: Add `ReplayIdStore` and `InMemoryReplayIdStore`, with tests for load/save/overwrite and per-`(subscriber, topic)` isolation.
- [ ] Task: Add `SubscriptionLeadership` with an always-leader default.
- [ ] Task: Add `subscribe.subscriber-id` (defaulting to `spring.application.name`) and `subscribe.on-invalid-replay-id` properties.
- [ ] Task: Auto-configure the in-memory store as the default bean; WARN at startup when it is active and handlers exist.

## Phase 2: Subscription uses the store
- [ ] Task: On first connect, resume from the stored position when present; otherwise use `initial-replay`.
- [ ] Task: Save after each handled batch and after each keepalive response.
- [ ] Task: Treat a failed `load` as a failed connect (backoff, `RECONNECTING`, never `initial-replay`).
- [ ] Task: Log a failed `save` at ERROR at most once a minute per topic and keep consuming.
- [ ] Task: Apply `on-invalid-replay-id`: `EARLIEST`, `LATEST`, or `FAIL` with a new `REPLAY_GAP` state; log at ERROR.
- [ ] Task: Check `SubscriptionLeadership` before connecting.

## Phase 3: JDBC store
- [ ] Task: Add optional `spring-jdbc` and test-scoped H2 dependencies; record them in `conductor/tech-stack.md`.
- [ ] Task: Implement `JdbcReplayIdStore` with portable update-then-insert saves, including the duplicate-key race.
- [ ] Task: Add PostgreSQL, MySQL and H2 schema scripts and `replay.jdbc.initialize-schema` / `replay.jdbc.table-name`.
- [ ] Task: Auto-configure the JDBC store when `spring-jdbc` and a `DataSource` are present; fail at startup when no subscriber ID can be resolved.
- [ ] Task: End-to-end test: restart a subscription against the same H2 database and resume after the saved position.

## Phase 4: Health and documentation
- [ ] Task: Report per-topic `state`, `lastSavedAt`, `lastSaveError` and `replayGap`; DOWN only for `REPLAY_GAP` (and the existing conditions).
- [ ] Task: README: at-least-once delivery, idempotent handlers, single-subscriber rule, JDBC setup and DDL, Redis example, new properties.
- [ ] Task: Conductor - User Manual Verification 'Health and documentation' (Protocol in workflow.md)
