# ADR-0008: Hash-chained audit log

- **Status:** Accepted
- **Date:** 2026-12-09
- **Related:** DESIGN §6.2, §9, §17.15, §17.16; plan M7-04, M7-04a, M7-05; ADR-0003 (ledger), ADR-0004 (outbox)

## Context

Landlords set prices, suspend meters and end tenancies, and tenants pay them in advance. When the two disagree ("the
rate was changed after I paid", "I never suspended that meter"), MeterPay has to show who did what and when, and the
record has to be more convincing than an ordinary table that anyone with database access can edit without a trace.

The ledger already proves where money went, but not who changed a tariff or cleared a tamper flag. Application logs
are not a record either: they rotate, and they are not written in the same transaction as the action.

## Decision

**Audited actions are appended to one table, `audit_log`, where each row's hash covers the row and the previous row's
hash. An admin endpoint recomputes the chain on demand.**

- `hash = SHA-256(prev_hash || canonical_json(row without hash))`. The first row follows 64 zeros. Canonical JSON has
  sorted keys and no whitespace, and times are cut to microseconds, so a row read back from JSONB and TIMESTAMPTZ
  hashes to the same value it was written with.
- **The record commits with the action.** `AuditService.record` requires the caller's transaction, so neither can exist
  without the other.
- **One writer at a time.** A writer takes a transaction-scoped Postgres advisory lock, reads the newest hash and
  inserts. The lock is held until commit, so `seq` order is chain order. A UNIQUE `prev_hash` backs it up: if two rows
  ever tried to follow the same one, the second insert would fail.
- Callers record last, to hold the lock briefly. Withdrawing a tariff is the one exception (DESIGN §17.16).
- **Append only.** A trigger refuses UPDATE and DELETE, and the repository has no method for either.
- **Scope:** what people do, and money the system moves. Automatic meter moves are left to their outbox events and
  alerts, because auditing them would put reading ingestion behind the lock.
- `GET /admin/audit/verify` walks the chain from the first row in one snapshot and names the first bad row. It also
  returns `headHash`, the newest hash.

## What the chain does and does not prove

| Change made directly in the database | Found by verification? |
|---|---|
| A row edited, hash left alone | Yes, at that row |
| A row edited and its own hash recomputed | Yes, at the next row, unless it was the newest |
| A row removed or inserted in the middle | Yes, at the next row |
| The newest rows removed, or the whole table emptied | No. Only a `headHash` kept elsewhere shows it |
| A row edited and every later hash recomputed | No. Only a `headHash` kept elsewhere shows it |

The hash uses no secret, so the chain is tamper evident against a careless or partial edit, not against someone with
full database access who rewrites everything after it. Closing that gap needs a copy of the head hash that the same
person cannot change. MeterPay returns the hash but does not yet store it anywhere else.

## Alternatives considered

- **A plain append-only table with the trigger only.** Simpler, with no lock. But whoever can switch the trigger off
  can edit a row and leave no sign of it.
- **Sign each row with a key (HMAC) held by the application.** Stops a database administrator forging rows, but not
  removing them, and brings key storage and rotation. It can be added on top of the chain later.
- **One chain per landlord or per building.** Less contention, but many heads to keep and check, system actions with no
  obvious owner, and a whole chain could vanish unnoticed.
- **Write audit rows from an outbox consumer.** Takes the lock out of the request. But the record would arrive after
  the action, and delivery is at least once, so the consumer would have to remove duplicates and the log could lag
  just when it is needed.
- **Hibernate Envers or database change capture.** Records how rows changed, not what a person meant to do, and has no
  tamper evidence.
- **A blockchain or a managed ledger database.** Stronger guarantees, but another system to run and pay for, far beyond
  what a v1 needs.

## Consequences

- Audited writes queue behind one lock across all instances, purchases and top-up settlements included. A slow
  transaction that already holds the lock delays every other audited write, which is why callers record last and never
  call another service over the network afterwards.
- A failed audit write fails the action. That is intended: an action that cannot be recorded does not happen.
- Verification reads every row, so its time grows with the log. Pages of 500 keep memory flat.
- Nothing runs the check on a schedule. An admin has to ask, and a break is then logged as an error.
- The hash format is frozen. Adding a field or changing how JSON is written would make old rows fail, so either needs a
  version marker that tells verification which rule a row follows. `AuditHashTest` pins a known hash to catch an
  accidental change.
- A wrong row cannot be corrected, only followed by another. Payloads therefore hold ids, amounts and states, never
  contact details or secrets, so a request to erase personal data does not have to break the chain.
- As for the ledger (V12), the trigger does not cover TRUNCATE, and the table's owner can switch it off. Production
  should run the application as a role that does not own the table (DESIGN §6.3).
- Enforced by `AuditChainTest.tamperedRowBreaksVerification`, `AuditLogIT` (concurrent writers form one chain, the
  trigger refuses changes) and `AuditVerificationIT` (a row edited with the trigger off is found).

## Revisit when

- The log has to convince someone who does not trust MeterPay's own administrators: publish `headHash` on a schedule to
  write-once storage in a separate account, and sign it.
- Waiting on the chain lock shows up in purchase latency: split the chain, or chain rows in batches.
- A full walk becomes too slow: verify from a stored checkpoint instead of from the first row.
