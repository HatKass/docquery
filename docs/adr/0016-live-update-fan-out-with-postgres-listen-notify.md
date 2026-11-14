# 0016. Live updates across api-service replicas: PostgreSQL LISTEN/NOTIFY

- **Status:** Accepted
- **Date:** 2026-11-14

## Context

The document library shows pipeline status live over Server-Sent Events (ADR 0005). Subscribers live in
the memory of the replica the browser is connected to. Until now a change was pushed only by the replica
that made it: an upload or delete through replica A never reached a browser on replica B, and a
`document.status` event reached only the replica that consumed it (one consumer group, so each status
change is applied to the database exactly once, ADR 0007). With two or more replicas (Kubernetes, or
`API_REPLICAS` behind Caddy) live status was unreliable, and "member removed" did not close streams on
other replicas, so revoked access lasted until the stream's timeout there.

Options considered:

| Option | Covers | Cost |
|---|---|---|
| A Kafka consumer group per replica on `document.status` | status changes only, not REST uploads/deletes or access revocation | unique group ids per pod, groups left behind on every restart |
| A new Kafka "broadcast" topic for all live events | everything | one more topic and producer path; events must still be sent after commit (outbox or best effort) |
| Redis pub/sub | everything | a new piece of infrastructure only for this |
| **PostgreSQL `LISTEN/NOTIFY`** | everything | one long-lived connection per replica; 8 KB payload limit |

## Decision

Every change that live streams care about (`document.created/updated/deleted`, `member.removed`,
`workspace.deleted`) is announced with `pg_notify('docquery_document_events', json)` **inside the
transaction that makes it** (`DocumentEventFanout`). PostgreSQL delivers notifications only when that
transaction commits, in commit order, and drops them on rollback: the same guarantee the former
after-commit listeners had, now for every replica. Each replica runs one listener thread with its own
connection (`PostgresNotificationListener`) and hands each notification to its local
`DocumentEventStreams`, which pushes it to that replica's subscribers of the workspace (or closes the
affected streams).

The payload carries ids and the document's metadata as committed (the same body as the REST API, a few
hundred bytes; never file content). Should a payload ever exceed the 8,000-byte limit, it is sent without
the document and receivers read the current state. The same path is used with one replica, so the
single-instance setup exercises it in every test.

## Consequences

- Live status, uploads, deletes and access revocation reach every browser regardless of replica, without
  new infrastructure: the database is already a hard dependency. `DocumentEventFanoutTests` runs a second
  "replica" (listener + streams on its own connection) and checks delivery, ordering, rollback and
  revocation.
- Delivery is asynchronous (milliseconds after commit) instead of on the committing thread; tests await it.
- Each replica holds one connection out of its pool (`DB_POOL_SIZE`, default 10). Notifications sent while
  a replica's listener is reconnecting are lost; the browser reloads the list whenever its stream
  reconnects (at the latest after `DOCUMENT_EVENT_STREAM_TIMEOUT`), so the UI converges.
- `LISTEN/NOTIFY` does not work through a transaction-mode connection pooler (PgBouncer in transaction
  mode): the listener must connect directly or through a session-mode pool. Revisit with a Kafka broadcast
  topic if the database moves behind such a pooler or the notification rate grows into thousands per
  second.
