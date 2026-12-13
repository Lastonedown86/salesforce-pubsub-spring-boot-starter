# ADR 0001: Durable replay IDs

- **Status:** Accepted
- **Date:** 2026-12-13
- **Track:** [`conductor/tracks/durable_replay_ids_20261213`](../../conductor/tracks/durable_replay_ids_20261213/)

## Context

`TopicSubscription` remembers the replay ID of the last event it saw, but only in memory. A dropped
stream resumes correctly; a restarted application does not. On restart every subscription starts
again from `salesforce.pubsub.subscribe.initial-replay` (default `LATEST`), so every event published
while the application was down is skipped without a word. The README's claim that "a dropped
connection doesn't lose events" holds only while the process stays up.

Two more behaviours make this worse once positions are persisted:

- When Salesforce rejects a replay ID (too old for the retention window, or otherwise invalid), the
  subscription logs a warning and restarts from `initial-replay`, which skips everything still
  retained.
- On a topic with no traffic, the stored position never moves, so it ages out of retention even
  though nothing was missed.

The starter is meant to be a public library, so the delivery guarantee has to be stated plainly
and has to hold.

### Why not `ManagedSubscribe`?

The Pub/Sub API proto vendored in this repository (`src/main/proto/pubsub_api.proto`) includes a
`ManagedSubscribe` RPC that keeps the position on the Salesforce side. That proto labels it an open
beta under Salesforce's Beta Services Terms, and it needs a `ManagedEventSubscription` record to be
created in the org first. A public library should not build its core delivery guarantee on a beta
feature. It may be added later as an opt-in subscription mode; this ADR does not depend on it.

## Decisions

### 1. A pluggable `ReplayIdStore`, keyed by subscriber and topic

```java
public interface ReplayIdStore {
    /** The saved position, or empty if this subscriber has never saved one for the topic. */
    Optional<byte[]> load(String subscriberId, String topic);

    /** Saves the position. Called from the subscription's callback thread. */
    void save(String subscriberId, String topic, byte[] replayId);
}
```

- The key is `(subscriber-id, topic)`. `salesforce.pubsub.subscribe.subscriber-id` defaults to
  `spring.application.name`, so two different applications sharing one database never overwrite
  each other's positions.
- The default bean is `InMemoryReplayIdStore`, which keeps today's behaviour. When it is the active
  store and at least one handler exists, the starter logs a WARN at startup saying positions are
  lost on restart and how to configure a durable store.

### 2. Save after each batch and after each keepalive

The position is saved once per `FetchResponse`, after every handler has run for every event in it.
It is also saved when Salesforce sends an empty keepalive response with a `latestReplayId`, so a
quiet topic's stored position stays inside the retention window.

**Delivery is at-least-once.** After a crash, up to `batch-size` events (at most 100) may be
delivered again. Handlers must be idempotent; `SalesforceEvent.eventId()` is the deduplication key.
The README will say this explicitly.

Rejected options: saving after every event (up to 100 store writes per batch for a duplicate window
of one event) and saving on a timer (cheapest, but an unbounded duplicate window). Committing the
replay ID inside the handler's own transaction was also not pursued; it would need a different,
transaction-aware store API.

### 3. A rejected replay ID falls back to `EARLIEST` by default

New property `salesforce.pubsub.subscribe.on-invalid-replay-id`:

| Value | Behaviour |
| :--- | :--- |
| `EARLIEST` (default) | Resubscribe from the oldest retained event. Loses only events already past retention; may redeliver many events, which idempotent handlers tolerate. |
| `LATEST` | Resubscribe from the newest event (today's behaviour). |
| `FAIL` | Stop the subscription in a new `REPLAY_GAP` state, not retried, and report health DOWN until an operator acts. |

In every mode the rejection is logged at ERROR and recorded in the health details (topic, rejected
replay ID, time). This setting is separate from `initial-replay`, which applies only when no
position has been saved yet.

### 4. One active subscriber per subscriber ID, enforced later

The Pub/Sub API has no consumer groups: every instance that subscribes receives every event. With
the store keyed by `(subscriber-id, topic)` and at-least-once saves, several instances sharing a
store do not lose events, but every instance runs every handler.

- This track documents the rule: run one subscribing instance per subscriber ID, and set
  `salesforce.pubsub.subscribe.enabled=false` on the others.
- `TopicSubscription` asks a `SubscriptionLeadership` interface whether it may connect. This track
  ships only an always-leader default.
- Leader election per topic, built on Spring Integration's `LockRegistry` (for example
  `JdbcLockRegistry`) as an optional dependency, is the **next track**.

### 5. Ship an in-memory store and a JDBC store, nothing else

- `InMemoryReplayIdStore` in the core.
- `JdbcReplayIdStore` in the same artifact. It is auto-configured when `spring-jdbc` is on the
  classpath and a `DataSource` bean exists; `spring-jdbc` is an optional dependency.
- Schema scripts for PostgreSQL, MySQL and H2, run according to
  `salesforce.pubsub.replay.jdbc.initialize-schema=embedded|always|never` (default `embedded`),
  following Spring Session JDBC and Spring Batch. The README shows the DDL for teams that manage
  schema with Flyway or Liquibase.
- Saves are portable: `UPDATE`, then `INSERT` if no row changed, then `UPDATE` again if the
  `INSERT` loses a duplicate-key race. No dialect-specific `MERGE` or `ON CONFLICT`.
- Other stores (Redis, files, …) are left to users through the interface. The README includes a
  short Redis example. Every store we ship is one we maintain.

### 6. Store failures: never guess a position, never stop for a failed save

- **A failed `load` when connecting counts as a failed connect.** The subscription goes to
  `RECONNECTING` and retries with the existing backoff. It never falls back to `initial-replay`,
  because that would silently skip events.
- **A failed `save` after a batch is logged at ERROR, at most once a minute per topic, and
  consumption continues.** The next batch's save overwrites the position anyway. A longer outage
  only widens the duplicate window after a restart. If it outlasts retention, decision 3 covers it.
- The health indicator reports `lastSavedAt` and `lastSaveError` per topic, but a failing store does
  **not** turn overall health DOWN. Kubernetes probes would otherwise restart or drain healthy pods
  because of a database problem, which makes the outage worse. Alert on `lastSavedAt` growing stale
  instead; the planned metrics track will add a gauge for it.

## Details settled while writing this ADR

These follow from the decisions above but were not discussed separately. Challenge them in review.

- **`byte[]`, not protobuf `ByteString`, in the store interface**, so implementers need no protobuf
  types. (`SalesforceEvent.replayId()` already exposes `ByteString` and is unchanged.)
- **A subscriber ID is required for a durable store.** If the active store is not the in-memory one
  and neither `subscriber-id` nor `spring.application.name` is set, startup fails and names both
  properties. A shared default ID would let unrelated applications overwrite each other's positions.
- **Within one process, a reconnect resumes from the in-memory position.** The store is read only
  on the first connect, or when no event has been seen yet. The in-memory value is never older than
  the stored one.
- **Saves run on the subscription's callback thread**, after the handlers, before the next
  `FetchRequest` is sent. Handlers already run on that thread, so this adds no new threading model.
  Moving handlers off that thread is a separate concern.
- **Default table name `SALESFORCE_PUBSUB_REPLAY`**, configurable with
  `salesforce.pubsub.replay.jdbc.table-name`. Columns: `SUBSCRIBER_ID`, `TOPIC` (primary key
  together), `REPLAY_ID` (binary), `UPDATED_AT`.
- **The shape of the health JSON changes:** each subscription becomes an object (`state`,
  `lastSavedAt`, `lastSaveError`, `replayGap`) instead of a bare state string. The starter is still
  `0.1.0-SNAPSHOT`, so this is acceptable now and would not be after a release.

## Consequences

- Positions survive restarts once a durable store is configured, and the README's guarantee becomes
  true and precise: at-least-once, with handlers responsible for deduplication.
- Running the starter in-memory is still possible but now announces its risk at startup.
- Users running several replicas still process every event several times until the leader election
  track lands. That is documented, not hidden.
- The starter gains an optional `spring-jdbc` dependency, three schema scripts, and an H2-backed
  test dependency.
