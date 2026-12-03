# ADR-0004: Transactional outbox instead of publishing to Kafka inside the transaction

- **Status:** Accepted
- **Date:** 2026-12-03
- **Related:** DESIGN §6.2 (`outbox_events`), §8.1, §8.2 step 5, §8.4, §17.5; plan M5-01, M5-05; ADR-0001 (modular
  monolith), ADR-0007 (idempotency)

## Context

Some state changes must reach other modules, and later other services, as events. A paid top-up announces
`WalletToppedUp`; a purchase announces `EnergyPurchased`, and the credit push consumer turns that into a command to a
physical meter. The state change lives in Postgres, the event in Kafka, and the two cannot share one transaction.

Publishing from inside the business transaction fails in both directions:

- **Sent, then rolled back.** The send succeeds and the commit fails (a constraint, a lost connection, a deadlock).
  The meter is credited for a purchase that never happened.
- **Committed, never sent.** The commit succeeds and the send fails, or the process dies between the two. The tenant
  has paid and the meter never hears about it.

Sending after commit only moves the gap: a crash between commit and send still loses the event, with nothing left to
retry from. Money is involved, so neither loss nor a phantom event is acceptable, and the stack is one Postgres and one
Kafka cluster with no transaction manager spanning both.

## Decision

**An event is a row written in the same transaction as the state change. A separate relay copies committed rows to
Kafka and marks them published. Events leave a module only this way.**

- `OutboxWriter.write` is MANDATORY: it refuses to run without a transaction, so an event cannot be written on its
  own. It takes the module's event record, which becomes the JSON payload, and copies the correlation ID from the MDC
  (generating one for scheduled jobs).
- The relay polls every second and locks up to 100 of the oldest unpublished rows with `FOR UPDATE SKIP LOCKED`. It
  sends each to `energy.events.v1` keyed by `aggregate_id`, waits for the acknowledgement (10 s at most), and marks the
  row published in the same transaction. A failed send counts an attempt and stops the batch, so later events of that
  poll do not overtake it.
- The message is an envelope: `eventId`, `eventType`, `aggregateType`, `aggregateId`, `occurredAt`, `payload`. Headers
  carry `X-Correlation-Id` and `X-Event-Type`.
- **Delivery is at least once.** A send acknowledged just before a failed commit is sent again. Every consumer is
  idempotent: on `eventId`, or on a key the event carries whose effect can only happen once. The credit push consumer
  uses the purchase id: the purchase's status, and the gateway's own reference check, make a repeat a no-op.
- **No ordering promise between instances.** Order holds within one relay's batch only, so consumers must not depend
  on the order of events about one aggregate.

## Alternatives considered

- **Send inside the transaction.** The two failure modes above. Rejected.
- **Send after commit (`@TransactionalEventListener(AFTER_COMMIT)`).** Simple, but a crash or a Kafka outage between
  commit and send loses the event for good, with no record that it was owed.
- **Kafka transactions, chained with the database transaction.** Not atomic: the two commits still happen one after the
  other, so a failure between them leaves the same gap. It also needs a transactional producer and read-committed
  consumers everywhere for no real gain.
- **Change data capture (Debezium reading the WAL).** The right tool at scale and with no polling, but it adds Kafka
  Connect, a connector to configure and operate, and replication slots to watch. Too much infrastructure for a single
  deployable on one small VM.
- **No broker: modules call each other's services.** Fine inside the monolith for queries, but the credit push talks to
  slow, unreliable hardware and must retry with backoff outside the purchase request. A durable queue is what gives it
  that.

## Consequences

- An event exists if and only if its state change committed. Proven by
  `OutboxIT.eventIsNotPublishedWhenTheBusinessTransactionRollsBack` and `anEventCannotBeWrittenOutsideATransaction`;
  two relays never publish one event twice in one pass (`relaysRunningTogetherPublishEachEventOnce`).
- Events arrive about a second late. Nothing user-facing waits on them: the purchase response is already final, and
  the meter is caught up by the push.
- Every consumer must be idempotent and order-tolerant. This is a rule for each new consumer, checked in review and by
  a test that delivers the same event twice.
- A poll holds its row locks while it waits for Kafka, so batch size and send timeout bound lock time. A Kafka outage
  stops publishing but not business writes: rows wait, and drain when Kafka returns.
- `outbox_events` grows forever. Published rows are not deleted yet.
- The correlation ID crosses the outbox in a header, so a request can be followed into the consumer's logs (§8.4).

## Revisit when

- The relay's polling load or the one-second delay matters, or there are several instances and per-aggregate order is
  needed: move to CDC, or partition the relay by aggregate.
- `outbox_events` is large enough to slow the relay's index scan: add a retention job for published rows.
- A module is split out into its own service: the outbox stays, and that service gets its own.
