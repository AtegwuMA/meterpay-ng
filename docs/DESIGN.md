# MeterPay: System Design

Backend for a prepaid electricity sub-metering platform for multi-unit residential buildings in Nigeria. Served by React (landlord web) and React Native (landlord and tenant mobile) frontends, which live in separate repositories.

Base package: `com.theodomart.energy`

---

## 1. Problem

In Nigerian multi-unit buildings (flats, compounds, hostels), one utility meter usually feeds many households. Landlords split the bill by guesswork, tenants dispute it, and the landlord ends up pre-financing everyone's electricity. Prepaid sub-meters fix the hardware side, but someone still has to sell units, track consumption, collect money, and cut off defaulters fairly.

MeterPay lets a landlord register buildings, units and smart meters, set a tariff, and let tenants buy electricity from a wallet. Meters report readings, the platform deducts consumption from each meter's credit, and supply is cut off automatically when credit runs out and restored when the tenant buys more.

## 2. Goals and non-goals

**Goals**
- Correct money: every kobo traceable through a double-entry ledger
- Correct energy: every watt-hour of credit traceable through an append-only meter credit ledger
- Safe payments: idempotent, webhook-confirmed, reconciled
- Reliable telemetry ingestion: duplicate and out-of-order readings handled
- Runs locally with one command and no real hardware (meter simulator)

**Non-goals (v1)**
- Building the frontends in this repo
- Generating STS (Standard Transfer Specification) tokens for legacy keypad meters
- Payouts to landlord bank accounts (revenue is tracked, settlement is manual)
- Multi-currency

## 3. Glossary

| Term | Meaning |
|---|---|
| Building | A property owned or managed by a landlord |
| Unit | A flat or room inside a building |
| Tenancy | A tenant's assignment to a unit for a period |
| Meter | A smart sub-meter installed on a unit |
| Register | The meter's cumulative energy counter (Wh), only ever increases |
| Credit | Prepaid energy available on a meter (Wh) |
| Wallet | A tenant's money balance (kobo) |
| Vend | Converting wallet money into meter credit |
| Cutoff | Opening the meter relay when credit reaches zero |

## 4. Tech stack

| Concern | Choice |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot (latest stable at M0, recorded in ADR-0001) |
| Build | Maven wrapper |
| Database | PostgreSQL 16, Flyway migrations |
| Cache, rate limiting | Redis 7, Bucket4j |
| Messaging | Apache Kafka (KRaft mode, no ZooKeeper) |
| Security | Spring Security with its OAuth2 resource server (Nimbus) for JWT access tokens, rotating refresh tokens |
| Payments | Paystack (behind `PaymentGateway` interface) |
| Meters | `MeterGateway` interface: simulator (default), Tuya adapter (optional profile) |
| API docs | springdoc-openapi |
| Testing | JUnit 5, AssertJ, Mockito, Testcontainers, WireMock, ArchUnit |
| Quality | JaCoCo (coverage gate), Spotless (formatting) |
| CI | GitHub Actions |
| Observability | Actuator, Micrometer with `micrometer-registry-prometheus` (the standard Micrometer registry for scraping, 17.20), JSON logs with correlation IDs |

## 5. Architecture

Modular monolith. One deployable, internally split into feature modules with enforced boundaries (ArchUnit). Kafka is used for telemetry ingestion and for domain events leaving a module, published through a transactional outbox.

```mermaid
flowchart LR
    subgraph Clients
        LW[Landlord web]
        LM[Landlord mobile]
        TM[Tenant mobile]
    end
    PS[Paystack]
    SIM[Meter simulator / Tuya]

    subgraph MeterPay API
        API[REST controllers /api/v1]
        MOD[Feature modules]
        OUT[Outbox relay]
        CON[Kafka consumers]
    end

    PG[(PostgreSQL)]
    RD[(Redis)]
    KF[[Kafka]]

    LW & LM & TM --> API
    PS -- webhook --> API
    API --> MOD
    MOD --> PG
    MOD --> RD
    MOD -- payment init / verify --> PS
    OUT --> KF
    SIM -- readings --> KF
    KF --> CON --> MOD
    MOD -- credit push / relay --> SIM
```

### 5.1 Package layout (package by feature)

```
com.theodomart.energy
├── MeterPayApplication.java
├── common/            errors, ProblemDetail handler, correlation ID filter, Clock bean, Money, Energy and Role types, paging response, constraint name lookup
├── security/          JWT issuing and verification, SecurityConfig, CurrentUser, ownership checks
├── identity/          users, registration, login, refresh tokens
├── property/          buildings, units, tenant invites, tenancies
├── meter/             meter registry, meter state machine
├── tariff/            tariff plans and versions
├── ledger/            accounts, journal entries, postings (money, kobo)
├── payment/           payment intents, Paystack adapter, webhooks, reconciliation
├── vending/           buy energy, meter credit ledger (Wh)
├── telemetry/         reading ingestion, consumption, cutoff and restore
├── alerting/          low credit, tamper detection, notifications
├── audit/             append-only hash-chained audit log
├── reporting/         consumption and revenue reports
├── outbox/            transactional outbox and relay
├── gateway/           MeterGateway interface, simulator, Tuya adapter
└── demo/              demo data for local runs, not a module: it only calls the others' services
```

Inside each feature module:

```
{module}/
├── api/           controllers, request/response DTOs (records)
├── service/       interfaces, plus the view records, commands and exceptions in their signatures
├── serviceImpl/   implementations only
├── domain/        JPA entities, enums, domain logic
├── repository/    Spring Data repositories
├── event/         domain event records (if any)
└── config/        configuration properties and beans (if any)
```

`service` holds a module's whole public contract, because rule 2 below forbids other modules from reaching anywhere else. Enums in `domain` therefore cross module boundaries as strings in view records. `Role` lives in `common` because every module authorises against it.

Modules may depend on each other's `service` packages in both directions as long as the bean graph stays acyclic. Example: `property` calls `security`'s `OwnershipService`, which reads ownership through `property`'s `BuildingOwnerLookup`.

### 5.2 Architecture rules (enforced by ArchUnit tests)

1. Controllers and any other consumer depend on `service` interfaces, never on `serviceImpl`.
2. A module may only use another module through its `service` package and its `event` records (the contract its Kafka consumers read). No cross-module repository or entity access.
3. Controllers never return JPA entities, not even inside generics such as `ResponseEntity<List<Entity>>`. Only records.
4. `ledger`, `audit` and `tariff` repositories expose no delete methods: they may not extend `CrudRepository` or `JpaRepository`, which bring `deleteById` and friends, nor declare `delete*` or `remove*` methods.
5. No class outside `common` declares a `double`, `Double`, `float`, `Float` or `BigDecimal` field. This covers every field, not only money and energy, so renaming a field cannot dodge it (ADR-0002). Nothing here needs fractions: voltage is in decivolts, power in whole watts.
6. `ledger` depends on no other feature module except `security`. Every module that moves money calls the ledger, so the ledger calling back would tie money rules to the modules they serve. This is stricter than 5.1 allows for other modules. There is no general cycle rule: `property` and `security` already call each other's services (5.1), and Spring refuses a constructor cycle between beans at startup.

## 6. Domain model

### 6.1 Units of measure

- Money: `long` kobo, wrapped in a `Money` record. `BIGINT` in Postgres. Never `double`, `float` or `BigDecimal` in entities.
- Energy: `long` watt-hours (Wh), wrapped in an `Energy` record. `BIGINT` in Postgres.
- Tariff rates: kobo per kWh as `long`. Conversion from money to energy uses integer arithmetic with explicit rounding that never gives the tenant more energy than they paid for (floor of Wh delivered), documented in ADR-0005.
- Time: `Instant` in UTC everywhere, read from an injected `Clock`. Displayed in Africa/Lagos by clients.
- Calendar dates (`tenancies.starts_on`, `ends_on`): `DATE`, the current date in Africa/Lagos, because that is the day the landlord and tenant see.

### 6.2 Entities (core fields)

All tables: `id UUID PK`, `created_at TIMESTAMPTZ`, snake_case columns. Mutable tables also have `updated_at` and `version BIGINT` (optimistic locking).

**users**: `email UNIQUE`, `phone UNIQUE NOT NULL`, `password_hash`, `full_name`, `role` (LANDLORD, TENANT, ADMIN), `status` (ACTIVE, DISABLED). Uniqueness only holds on one canonical form, so both have a CHECK: `email` is trimmed and lower case, `phone` is E.164 (`+2348031234567`). Registration converts `08031234567` and `2348031234567` to E.164.

**refresh_tokens**: `user_id`, `token_hash UNIQUE` (SHA-256 hex), `family_id`, `expires_at`, `revoked_at`, `replaced_by`. CHECK: a replaced token is always revoked.

**buildings**: `landlord_id`, `name`, `address`, `state`, `lga`

**units**: `building_id`, `label` (e.g. "Flat 3B"). Unique index on (`building_id`, `lower(label)`), and labels are stored trimmed with inner spaces collapsed, so "Flat 3B" and "flat  3b" cannot both exist in one building.

**tenant_invites**: `unit_id`, `code_hash UNIQUE` (SHA-256 hex), `created_by`, `expires_at`, `accepted_at`, `accepted_by`, `revoked_at`. Partial unique index: one open invite per unit (`accepted_at` and `revoked_at` both NULL). See 8.5.

**tenancies**: `unit_id`, `tenant_id`, `starts_on`, `ends_on NULL`, `status` (ACTIVE, ENDED). Partial unique index: one ACTIVE tenancy per unit. CHECKs: `ends_on` is set exactly when ENDED, and is not before `starts_on`. Ended rows stay as history.

**meters**: `landlord_id`, `unit_id NULL`, `serial_number`, `gateway_type` (SIMULATED, TUYA), `external_device_id`, `status`, `last_register_wh`, `last_reading_at`, `credit_balance_wh`, `low_credit_threshold_wh`. `landlord_id` gives a meter an owner before it is assigned to a unit. Serials are stored upper case (CHECK) and are unique across all landlords' meters in use, since a serial is one physical device. CHECK: a TUYA meter needs `external_device_id`. `credit_balance_wh` has no sign check, because credit can overshoot below zero before cutoff (7.2). `low_credit_threshold_wh` defaults to 5000 when registering. `status_before_suspension` holds the state to resume to, and is set exactly when `status` is SUSPENDED (CHECK). `last_relay_closed` (M7-02, V21) is the relay state the meter reported with its newest reading, null before the first. One row is one installation, so an assigned meter cannot be moved to another unit (see 17). `assigned_at` is set exactly when the meter has a unit, and `decommissioned_at` exactly when it is DECOMMISSIONED (CHECKs, M7-07, V24). `unit_id`, `serial_number` and (`gateway_type`, `external_device_id`) are unique only among meters that are not decommissioned (partial indexes), so a unit keeps its replaced meters as history and a refurbished device can be registered again as a new row.

**tariff_plans**: `building_id UNIQUE`, `name`. One plan per building, because a purchase only knows its meter's building and so has no way to choose between plans. The plan is created with the building's first version and does not change after that.
**tariff_versions**: `plan_id`, `rate_kobo_per_kwh`, `platform_fee_basis_points`, `effective_from`. Versions are immutable. The active version is the latest with `effective_from <= now`. UNIQUE(`plan_id`, `effective_from`). A landlord sets only the rate and the effective date. The platform fee is the platform's rate, from config (`meterpay.tariff`), and is copied onto each new version so that changing it never reprices an existing one: a new fee is a commercial change, and reaches a building when its landlord next sets a price. An effective date in the past is refused, because a backdated version would claim a price applied when tenants were charged something else.
A landlord can withdraw a version only before it starts (M7-04a, V23, see 17.16). `withdrawn_at` is set by one conditional UPDATE, with the time from the injected `Clock`, `WHERE id = ? AND effective_from > ? AND withdrawn_at IS NULL`. If no row changes the answer is 409, because the version has started and can only be replaced by a newer one. The active version lookup ignores withdrawn rows, and the unique rule on `plan_id`, `effective_from` becomes a partial index on rows that are not withdrawn, so the same moment can be rescheduled. A version that has ever applied to a purchase is therefore permanent.
**tax_rates**: `vat_basis_points` (750 = 7.5%), `effective_from UNIQUE`. VAT is a legal rate that applies to every building, not part of a landlord's price, so it is not stored on tariff versions. Rows are immutable, and a law change is one new row with a future `effective_from`, added by a migration: every building then changes on that date with nothing for landlords to do. The application only reads this table, and V9 seeds the first row because a purchase cannot be priced without one.

**ledger_accounts**: `owner_type` (TENANT, LANDLORD, PLATFORM), `owner_id NULL`, `type` (see 6.3), `currency` ('NGN'), `balance_kobo`, `version`. UNIQUE NULLS NOT DISTINCT(`owner_type`, `owner_id`, `type`): platform accounts have no owner, and a plain UNIQUE treats NULLs as different, so it would allow duplicates. CHECKs: `owner_id` is NULL exactly for PLATFORM, each type belongs to one kind of owner (6.3), and only TENANT_WALLET has a floor of zero.

**journal_entries**: `entry_type` (WALLET_TOPUP, ENERGY_PURCHASE, REFUND, ADJUSTMENT), `reference_type`, `reference_id` (both or neither), `idempotency_key UNIQUE` (not blank), `description`, `posted_at`
**postings**: `journal_entry_id`, `account_id`, `direction` (DEBIT, CREDIT), `amount_kobo > 0`

**payment_intents**: `tenant_id`, `amount_kobo > 0`, `status`, `idempotency_key UNIQUE` (64 hex characters, see 7.1), `gateway` (PAYSTACK), `gateway_reference UNIQUE NULL`, `authorization_url`, `failure_reason`, `paid_at`, `version`. CHECKs tie the fields to the state: `paid_at` is set exactly when PAID or REFUNDED, `failure_reason` exactly when FAILED, and `authorization_url` from PAYMENT_PENDING on.
**payment_events**: append-only log of every gateway interaction (`intent_id` NULL when a message matches no intent, `event_type`, `payload JSONB`, `correlation_id`). A statement trigger refuses UPDATE and DELETE, as for the ledger. From M4-07 every call to the gateway writes one row (INITIALIZE_SUCCEEDED or _FAILED, VERIFY_SUCCEEDED or _FAILED) through a decorator around the Paystack adapter, and every correctly signed webhook writes WEBHOOK_RECEIVED, repeats included. The payload is what we sent and what we understood of the answer (reference, amount, outcome, status, duration, retryable), never Paystack's raw body, which carries the tenant's email and card details. `correlation_id` is the request's, or the job run's. Each row commits in its own transaction, so it survives a rollback of the work after it, and a row that cannot be written is logged as a warning rather than failing the payment.
**webhook_receipts**: `gateway`, `event_id`, `signature_valid`, `payload JSONB`, `received_at`, `processed_at`. Unique on (`gateway`, `event_id`) among correctly signed receipts only: a unique key over all receipts would let a forged webhook carrying a real event id arrive first and make the genuine one look like a repeat. A badly signed receipt can never be marked processed (CHECK). Paystack events have no id of their own, so `event_id` is the event type and Paystack's transaction id (`charge.success:302961`), falling back to the reference.

**energy_purchases**: `tenant_id`, `meter_id`, `amount_kobo`, `vat_basis_points`, `vat_kobo`, `fee_kobo`, `net_kobo`, `energy_wh`, `tariff_version_id`, `journal_entry_id`, `idempotency_key UNIQUE`, `status` (COMPLETED, CREDIT_PUSH_PENDING, CREDIT_PUSHED). The row is the receipt: it keeps the split and the prices it was worked out with. `idempotency_key` is SHA-256 hex of the tenant and the client's key, as for top-ups. `journal_entry_id` is UNIQUE, and the journal entry's reference is the purchase. CHECKs: `vat_kobo + fee_kobo + net_kobo = amount_kobo`, VAT and fee may be 0, net and `energy_wh` may not. M5-03 creates rows as CREDIT_PUSH_PENDING; COMPLETED is not used yet.
**meter_credit_entries**: append-only. `meter_id`, `type` (PURCHASE, CONSUMPTION, ADJUSTMENT), `delta_wh` (signed), `balance_after_wh`, `reference_id` (required). A CHECK ties the sign to the type: PURCHASE adds, CONSUMPTION takes away, ADJUSTMENT is never zero. UNIQUE (`type`, `reference_id`) makes a change idempotent. A statement trigger refuses UPDATE and DELETE. The entries live in `vending`, the running balance on `meters` in `meter`: `MeterCreditService.apply` (M5-02, MANDATORY transaction) reads the balance through `MeterService`, inserts the entry with ON CONFLICT DO NOTHING (a repeat returns the first entry, a different change under the same reference is 422 `IDEMPOTENCY_KEY_REUSED`), then changes the balance through `MeterService`, flushed against the meter's `@Version`. A concurrent change to the same meter fails with 409 `CONCURRENT_MODIFICATION` and rolls the entry back with it; the caller retries its whole unit of work. It does not look at the meter's status or move it between states: purchases (M5-03) and consumption (M6) decide that.

**meter_settlements** (M6-08, 17.10): one row per ended tenancy whose unit has a meter, keyed by `tenancy_id`, so a duplicate `TenancyEnded` finds the row and changes nothing. `meter_id`, `tenant_id`, `landlord_id`, `ended_at`, `status` (PENDING, SETTLED), and once settled `settled_from` (READING, TIMEOUT), `refund_kobo`, `refunded_wh`, `settled_at`. CHECKs tie the settled fields to the status. Partial indexes on pending rows by meter (every reading looks) and by `ended_at` (the timeout job).

**meter_readings**: `meter_id`, `register_wh`, `voltage_dv` (decivolts), `power_w`, `relay_closed BOOLEAN`, `read_at`, `received_at`. UNIQUE(`meter_id`, `read_at`), which is also the primary key (Postgres needs the partition column in every unique key of a partitioned table). `voltage_dv` and `power_w` may be NULL for devices that do not report them. Partitioned by UTC calendar month (range on `read_at`), named `meter_readings_YYYY_MM` (M6-01). The SQL function `ensure_meter_readings_partition(date)` creates a month's partition if it is missing, under an advisory lock so instances never race. The migration creates this month and the next three; `MeterReadingPartitionJob` runs at startup and every 12 hours and keeps `meterpay.telemetry.partitions.months-ahead` (3) months ahead. There is no default partition: a reading for a month without one is refused, which a default partition would accept and then block attaching that month's partition.

**alerts**: `meter_id`, `type` (LOW_CREDIT, CUTOFF, SETTLED_WITHOUT_FINAL_READING, TAMPER_REGISTER_DECREASE, TAMPER_CONSUMPTION_WHILE_CUTOFF, READING_GAP, METER_REPLACED_UNBILLED_GAP), `severity`, `status` (OPEN, ACKNOWLEDGED, RESOLVED), `details JSONB`

As built (M7-01, V20): `landlord_id` is the meter's landlord, copied when the alert is raised (a meter never changes landlord), and decides who sees it. `details` is the payload of the event that raised it, and `source_event_id` is unique, so one event raises one alert however often it is delivered. `raised_at` is when the event happened. `acknowledged_at`/`_by` and `resolved_at`/`_by` record who moved it, with CHECKs that they match the status. The type fixes the severity (INFO, WARNING, CRITICAL): LOW_CREDIT is INFO, CUTOFF, SETTLED_WITHOUT_FINAL_READING and READING_GAP are WARNING, the two tamper types are CRITICAL (M7-02, V21). Each new type adds itself to the CHECK with its own migration.

**audit_log**: append-only. `actor_id`, `action`, `target_type`, `target_id`, `payload JSONB`, `prev_hash`, `hash`, `occurred_at`. `hash = SHA-256(prev_hash || canonical_json(row without hash))`. As built (V22, 17.15): a `seq` identity column gives the chain's order, `actor_id` is null when the system acted, `prev_hash` and `hash` are UNIQUE (one successor per row), and a statement trigger refuses any UPDATE or DELETE, as for the ledger.

**outbox_events**: `aggregate_type`, `aggregate_id`, `event_type`, `payload JSONB`, `correlation_id NOT NULL`, `created_at`, `published_at NULL`, `attempts`. `OutboxWriter` copies `correlation_id` from the MDC, or generates one when there is none (scheduled jobs), so every event can be traced. `OutboxWriter.write` must join a transaction (MANDATORY) and takes the module's event record, whose components become the payload. The relay polls every second, locks up to 100 of the oldest unpublished rows with `FOR UPDATE SKIP LOCKED`, sends each to `energy.events.v1` keyed by `aggregate_id` and waits for the acknowledgement (10 s at most), then marks it published, all in one transaction. A failed send counts an attempt and stops the batch, so later events of the poll do not overtake it. The message value is an envelope (`eventId`, `eventType`, `aggregateType`, `aggregateId`, `occurredAt`, `payload`); headers carry `X-Correlation-Id` and `X-Event-Type`. Delivery is at least once (a send acknowledged just before a failed commit is sent again), so consumers deduplicate on `eventId`. Order holds within one relay's batch but not between instances, so consumers must not depend on the order of events about one aggregate.

### 6.3 Ledger accounts

| Account | Owner | Normal balance |
|---|---|---|
| TENANT_WALLET | Tenant (one per user, created at registration) | Credit (liability: money we hold for the tenant) |
| LANDLORD_REVENUE | Landlord | Credit |
| GATEWAY_CLEARING | Platform | Debit (money in transit from Paystack) |
| VAT_PAYABLE | Platform | Credit |
| PLATFORM_FEE_REVENUE | Platform | Credit |

**Invariants (tested):**
- Every journal entry has at least two postings and total debits equal total credits.
- Postings and journal entries are never updated or deleted. Corrections are new reversing entries. The database enforces this with a statement trigger (V12) that refuses any UPDATE or DELETE on either table, so a script cannot break it either. TRUNCATE is still possible, and so is disabling the trigger as the table owner: production should run the application as a role that does not own these tables.
- A TENANT_WALLET balance can never go below zero. Enforced in code under a row lock or optimistic version check, plus a DB CHECK on a constrained balance column.
- `SUM(balance_kobo)` across accounts, signed by normal balance, is always zero. A scheduled job verifies this and raises an alert if not.
- Every account's `balance_kobo` equals the signed sum of its own postings: the balance is a running total kept for speed, and the postings are the record. The same job counts accounts that have drifted (M3-07).

**Posting (M3-03).** `LedgerService.post` checks the lines balance before anything is written, then inserts the entry and its postings, then updates each account once, with the net of its lines, in order of the account id as text (the order Postgres sorts a UUID column, so later SQL locking can use `ORDER BY id` and agree). Updates in one fixed order stop two entries over the same accounts from deadlocking. A wallet short of funds stops the whole entry with 422 `INSUFFICIENT_WALLET_BALANCE`; From M3-05a the entry's accounts are locked with `SELECT ... FOR UPDATE ORDER BY id` before any balance is read, so postings over the same accounts wait their turn instead of failing; `@Version` stays as a backstop. Every purchase locks the platform VAT and fee accounts, so purchases are serialised through those rows: throughput is bounded by how fast one posting commits, which is ample at this scale. A larger system would stop keeping a running total on platform accounts. Called on its own, `post` still runs each attempt in a new transaction and retries a concurrency failure (a lost version check or a deadlock the database broke), up to 3 attempts in all, then gives 409 `CONCURRENT_MODIFICATION`. Inside a caller's transaction it does not retry, because a failed attempt has spoiled that transaction: the caller retries its whole unit of work. `post` joins the caller's transaction, so a purchase and its entry commit together. Posting is idempotent (M3-04): the entry is inserted with `ON CONFLICT (idempotency_key) DO NOTHING` before any balance moves. If the key is taken, the existing entry is returned and nothing changes, provided the type, reference and lines match; otherwise 422 `IDEMPOTENCY_KEY_REUSED`. Catching the unique violation instead would abort the caller's transaction, which in a purchase is the purchase itself.

### 6.4 Posting recipes

**Wallet top-up confirmed (₦5,000):**
| Account | Debit | Credit |
|---|---|---|
| GATEWAY_CLEARING | 500000 | |
| TENANT_WALLET | | 500000 |

**Energy purchase (₦2,000, VAT 7.5% inclusive, fee 2%):**
- gross = 200000, vat = gross × 750 / 10750 (rounded half up, ADR-0010) = 13953, fee = (gross − vat) × 200 / 10000 (floor) = 3720, net = gross − vat − fee = 182327

| Account | Debit | Credit |
|---|---|---|
| TENANT_WALLET | 200000 | |
| VAT_PAYABLE | | 13953 |
| PLATFORM_FEE_REVENUE | | 3720 |
| LANDLORD_REVENUE | | 182327 |

Energy delivered = floor(net_kobo × 1000 / rate_kobo_per_kwh) Wh. At ₦225/kWh (22500 kobo): floor(182327 × 1000 / 22500) = 8103 Wh. VAT and fees come out of the amount paid, so they reduce the energy instead of being charged on top (ADR-0005).

## 7. State machines

### 7.1 Payment intent

```
INITIATED --gateway init ok--> PAYMENT_PENDING
INITIATED --gateway init failed--> FAILED
PAYMENT_PENDING --webhook charge.success / verify success--> PAID
PAYMENT_PENDING --webhook failed / verify failed--> FAILED
PAYMENT_PENDING --expired (60 min) after final verify--> FAILED
PAID --refund issued--> REFUNDED
```

- The intent row is created and committed BEFORE calling Paystack.
- `idempotency_key` = SHA-256 hex of `tenant_id` + `:` + the client's `Idempotency-Key` header (at most 255 characters). Enforced by the UNIQUE constraint, not by check-then-insert. A duplicate insert returns the existing intent.
- Transitions are guarded in one place (`PaymentIntent.transitionTo`). Illegal transitions throw `IllegalStateTransitionException` (409).
- PAID is reached at most once. The wallet credit posting uses `idempotency_key = "topup:" + intent_id`, so even a double webhook cannot double-credit.
- The gateway sits behind `PaymentGateway` (M4-02): `initialize` and `verify`, with a 3 s connect and 10 s read timeout and HTTP/1.1. Every failure is one `PaymentGatewayException` (502) with a fixed message, never the provider's words, plus a `retryable` flag: timeouts, refused connections, 5xx and 429 are retryable; any other 4xx and an unreadable answer are not. After a timeout the request may have reached Paystack, so the caller verifies rather than initialising again. Paystack statuses map to three outcomes: `success` is SUCCESS, `failed` and `reversed` are FAILED, and everything else (abandoned, ongoing, anything new) is PENDING, since calling an unfinished payment FAILED could refuse money that was paid. A SUCCESS without `paid_at` is not believed. `PAYSTACK_SECRET_KEY` has no default and must start with `sk_`.
- The webhook (M4-04) is only a prompt to look. A badly signed one gets 401, is stored unprocessed and causes no call to Paystack. A signed one is stored (or found, if a repeat) and committed; a repeat already processed gets 200 at once. Only `charge.success` is acted on; other events, and charges whose reference is not one of our intents, are acknowledged with 200 and ignored. Otherwise the intent is verified with Paystack outside any transaction; if that call fails the answer is 502, the receipt stays unprocessed and Paystack's retry finishes the job. The settlement then runs in one transaction under a row lock on the intent: SUCCESS for the same reference, amount and NGN marks it PAID and posts the top-up entry; a SUCCESS for anything else marks it FAILED with the reason and credits nothing, since crediting the intent's amount for a different payment would be wrong either way; FAILED fails a pending intent; PENDING changes nothing. A SUCCESS for an intent that is already FAILED or still INITIATED is logged as an error for a person and changes nothing, because no state move fits money that arrived late. The same transaction writes the `WalletToppedUp` outbox event (M5-01), whichever path settled it: webhook, reconciliation or status check.

### 7.2 Meter

```
PROVISIONED --assigned to unit + first reading--> ACTIVE
ACTIVE --credit <= threshold--> LOW_CREDIT
LOW_CREDIT --credit > threshold--> ACTIVE
ACTIVE|LOW_CREDIT --credit <= 0--> CUTOFF          (relay open command sent)
CUTOFF --purchase credits meter--> ACTIVE          (relay close command sent)
any operational --tamper rule fires--> TAMPER_SUSPECTED
TAMPER_SUSPECTED --admin/landlord clears--> previous state
any --landlord suspends--> SUSPENDED
SUSPENDED --landlord resumes--> previous state    (CUTOFF instead if credit <= 0, 17.9)
any --decommission--> DECOMMISSIONED (terminal)
```

"Operational" means ACTIVE, LOW_CREDIT and CUTOFF, so a PROVISIONED meter has no tamper or credit moves. No state moves to itself. A purchase on a CUTOFF meter always goes through ACTIVE, even if the new credit is below the threshold. `MeterStatus` is the only place that defines these moves, and `Meter.transitionTo` the only way to make one.

Suspending saves the current state in `status_before_suspension`, and a suspended meter can then move only to that state or to DECOMMISSIONED, so no other flow can reactivate it. Repeating a suspend, or resuming a meter that is not suspended, is a 409. A suspension sends no relay command and leaves the power on, and readings keep deducting while it lasts (17.9). So a meter suspended as ACTIVE or LOW_CREDIT whose credit is 0 or less resumes to CUTOFF, never to a state that would give free power.

A meter suspected of tampering (M7-02, 17.13) works as before apart from its state: readings keep billing, purchases go through, and the zero-credit cutoff still applies to the supply, as during a suspension (`MeterCutoff` once as its credit runs out, and a purchase that brings the credit back above zero closes the relay again). It has no LOW_CREDIT or CUTOFF moves of its own. Its landlord clears it, and it goes to the state its credit calls for now: CUTOFF at 0 or less, LOW_CREDIT at or below the threshold, ACTIVE above it, with no relay command, since the supply already followed the credit. A suspected meter can be suspended, and resumes to TAMPER_SUSPECTED.

Credit enforcement is two-layered: the purchased Wh is pushed to the meter (edge enforced), and the cloud independently opens the relay at zero (cloud enforced). Both go through `MeterGateway` (M5-04, module `gateway`): `pushCredit(device, energy, referenceId)` and `setRelay(device, OPEN | CLOSED)`, where a `MeterDevice` is the meter id, its gateway type and the vendor's device id. Callers retry, so a push with a reference already applied changes nothing, and setting the relay to its current state is harmless. `SimulatedMeterGateway` runs when `meterpay.gateway.simulator.enabled` is true (17.8): it holds each device's credit register, relay (CLOSED until told otherwise) and applied references in memory, refuses a meter of any other gateway type, and loses its state on restart. The cloud balance on `meters` stays the record. If the meter keeps reporting consumption while CUTOFF, a TAMPER_CONSUMPTION_WHILE_CUTOFF alert fires.

## 8. Key flows

### 8.1 Wallet top-up

```mermaid
sequenceDiagram
    participant T as Tenant app
    participant A as API
    participant DB as Postgres
    participant P as Paystack
    T->>A: POST /api/v1/wallet/top-ups (Idempotency-Key)
    A->>DB: insert payment_intent INITIATED (unique key)
    A->>P: initialize transaction (reference = intent id)
    P-->>A: authorization_url
    A->>DB: status PAYMENT_PENDING
    A-->>T: 201 { intentId, authorizationUrl }
    T->>P: pays
    P->>A: POST /api/v1/webhooks/paystack (signed)
    A->>A: verify HMAC-SHA512 signature
    A->>DB: insert webhook_receipt (unique event id)
    A->>P: verify transaction (amount, currency, reference)
    A->>DB: tx: intent PAID + journal entry + outbox WalletToppedUp
    A-->>P: 200
```

Fallbacks: a reconciliation job runs every 5 minutes and verifies PAYMENT_PENDING and INITIATED intents older than 10 minutes, oldest first, at most 100 a run (M4-05). It settles them by the same rules as the webhook (`TopUpSettlement`). A pending intent still unpaid at its final verify fails once it is 60 minutes old; one Paystack could not be asked about is never expired, and waits for the next run. An INITIATED intent never showed its payment page, so nobody can pay it: it fails once Paystack says it is not paid or does not know it. Only one instance runs the job, through a Postgres session advisory lock held on one pooled connection for the run (no extra dependency; Postgres releases it if the instance dies). `GET /api/v1/wallet/top-ups/{id}` also triggers a verify when the intent is still pending.

### 8.2 Buy energy

1. `POST /api/v1/meters/{meterId}/purchases` with amount and `Idempotency-Key`.
2. Lock the meter row (`SELECT ... FOR UPDATE`), then check the caller is the active tenant of the meter's unit (anyone else gets 404). Every purchase locks the meter first and the ledger accounts after it (6.3), so purchases of one meter queue instead of failing a version check, and two purchases cannot deadlock. A key already used returns its purchase here (200), whatever has changed since. A SUSPENDED or DECOMMISSIONED meter, or a building with no price, is 422 `METER_NOT_OPERATIONAL`. Any other state can buy, PROVISIONED included.
3. Load the active tariff version and the VAT rate, both as of one reading of the `Clock`, so a purchase at midnight cannot mix an old price with a new rate. A purchase records the VAT rate it used. The tariff version is cached in Redis and dropped when a version is added or withdrawn (17.18). The VAT rate is not cached: it is one small indexed lookup, and a row added by migration would not evict anything.
4. In one transaction: post the journal entry (fails with 422 `insufficient-wallet-balance` if the wallet is short; VAT or fee lines that round to 0 are left out), insert `energy_purchases` with ON CONFLICT on the key (losing means a request with the same key for another meter won: this transaction rolls back and the key is answered as a repeat), append `meter_credit_entries` PURCHASE, update `meters.credit_balance_wh`, move a CUTOFF meter to ACTIVE (and a LOW_CREDIT one once above its threshold, 7.2), write outbox `EnergyPurchased` (`purchaseId`, `tenantId`, `meterId`, `amountKobo`, `energyWh`, `meterWasCutOff`, `purchasedAt`).
5. Outbox relay publishes the event. The credit push consumer (group `vending-credit-push`, earliest offset, M5-05) skips other event types, then calls `MeterGateway.pushCredit` with the purchase id as reference and, if the meter was CUTOFF, `setRelay(CLOSED)`, unless the meter is CUTOFF again by then. The purchase then moves to CREDIT_PUSHED. A purchase already pushed is skipped, and one on a DECOMMISSIONED meter is logged and left pending: its credit moved to the replacement with the rest (17.1). A failure is retried with exponential backoff (`meterpay.vending.credit-push`: 1 s, doubling, at most 60 s apart, 8 retries). A malformed event, an unknown purchase or a meter the gateway cannot drive is not retried. Giving up logs the purchase id and leaves it CREDIT_PUSH_PENDING: the tenant is charged and the cloud balance credited, so they are not cut off for it, only the device register is behind.

### 8.3 Telemetry ingestion

1. Simulator (or Tuya bridge) publishes `MeterReading` to topic `meter.readings.v1`, keyed by `meter_id` (preserves per-meter ordering).
2. Consumer (group `telemetry-ingestion`, earliest offset, M6-03) inserts into `meter_readings` with ON CONFLICT on (`meter_id`, `read_at`): a duplicate is ignored (idempotent consumer). A reading keyed by another meter's id, or dated more than `max-clock-skew` (5 minutes) ahead of our clock, is refused: a meter clock far ahead would otherwise stay the newest reading for months and make every true reading look late. Each reading is counted in `meterpay.readings.ingested` by outcome (`stored`, `late`, `duplicate`); `meterpay.readings.lag` times read to stored.
3. Older-than-last readings are stored but do not trigger deduction. A reading is LATE when its meter already has a stored reading after it, so the result does not depend on M6-04 having updated `meters.last_reading_at`.
4. First reading on a meter row (`last_reading_at IS NULL`): set `last_register_wh` and deduct nothing, and skip the falling-register check. A counter starts at an arbitrary number on any device, new or reused, so treating it as usage would charge the tenant for the device's earlier history. A PROVISIONED meter on a unit becomes ACTIVE with this reading (7.2); readings taken while PROVISIONED only move the baseline, since there is no tenant's credit to draw on. A DECOMMISSIONED meter's readings are stored but change nothing.
5. Otherwise `consumed_wh = register_wh − meters.last_register_wh`. If negative, raise TAMPER_REGISTER_DECREASE and skip deduction. The baseline still moves to the new register, so use after a counter reset is billed from there. If positive on a CUTOFF meter whose previous reading already reported its relay open (`relay_closed = false`), raise TAMPER_CONSUMPTION_WHILE_CUTOFF and bill it: draw between the cutoff and the relay opening is expected and breaks no rule. Either rule moves an ACTIVE, LOW_CREDIT or CUTOFF meter to TAMPER_SUSPECTED and writes `MeterTamperDetected` (`meterId`, `unitId`, `rule`, `previousRegisterWh`, `registerWh`, `readAt`, `status`, `occurredAt`) in the reading's transaction; a meter in another state keeps it, and only the alert is raised (M7-02).
6. Append CONSUMPTION credit entry, update balance, evaluate thresholds, transition meter state, emit `LowCredit` / `MeterCutoff` events. All in the transaction that stored the reading (M6-04). The entry's reference is a name-based UUID of meter id and `read_at`, so one reading is billed once whatever the retries. A purchase changing the meter at the same moment fails the reading's transaction on the meter's version, and the consumer's retry runs it again. An ACTIVE meter at or below its threshold moves to LOW_CREDIT and writes `LowCredit` (`meterId`, `unitId`, `creditBalanceWh`, `lowCreditThresholdWh`, `occurredAt`); a suspended meter is billed but keeps its state (17.9). An ACTIVE or LOW_CREDIT meter whose credit is 0 or less moves to CUTOFF instead and writes `MeterCutoff` (`meterId`, `unitId`, `creditBalanceWh`, `occurredAt`); a suspended meter whose credit reaches 0 or less keeps its state but writes it too, once, as the credit runs out (17.9, M6-05).
7. Failed messages go to `meter.readings.v1.DLT` after 3 retries, 1 s apart (a database briefly away). What no retry can fix goes there at once: malformed JSON, an invalid reading, a meter that does not exist, a month with no partition. The DLT has one partition, keeps Spring's exception headers, and is replayed by hand.

A reading is `MeterReading` (`meterId`, `registerWh`, `voltageDv`, `powerW`, `relayClosed`, `readAt`), as JSON. `voltageDv` and `powerW` may be null for devices that do not report them.

The reading simulator (`SimulatedReadingProducer`, M6-02) runs when both `meterpay.gateway.simulator.enabled` and `meterpay.gateway.simulator.readings.enabled` are true: on in `local`, off in `test` (one IT switches it on), and set on the demo server with `METER_SIMULATOR_READINGS_ENABLED`. Every minute, each SIMULATED meter that is on a unit and not decommissioned takes a reading: demand follows a household load profile by Lagos time (night about 150 W, evening peak about 1,300 W), scaled 60% to 140% per meter and varied by up to 20% per reading. The device adds the energy drawn since its last reading only while its relay is closed; an open relay reports 0 W. A device the simulator has not seen since startup carries on from the meter's last reported register (or a random one if it never reported, as a used meter's counter would be), with its relay open if the meter is CUTOFF, so a restart is not mistaken for tampering. Publishing is fire and forget: the register is cumulative, so a lost reading loses no consumption. The simulated device does not cut itself off when its own credit register runs out: that register is lost on restart, so in the simulator only the cloud cutoff (M6-05) acts. One instance only, like the simulator's device state.

The supply consumer (group `telemetry-supply`, earliest offset, M6-05) reads `MeterCutoff` from `energy.events.v1` and calls `setRelay(OPEN)`, retried with exponential backoff like the credit push (`meterpay.telemetry.supply.*`). It acts only on a meter whose supply should still be off (CUTOFF, or suspended with its credit run out), so a duplicate or an event overtaken by a purchase changes nothing. Resume sends no relay command: a meter resuming into CUTOFF already had its relay opened when its credit ran out. A cutoff and a restore can race: the supply consumer opens the relay while the credit push closes it. Each re-reads the meter's state after its command and reverses the command if the state has moved on, so the relay ends open exactly when the supply should be off, whatever the order. A cutoff the consumer gives up on is logged as an error: the meter stays CUTOFF in the cloud, so the debt is still billed, but the power is still on.

The simulator publishes `meter_id` directly. A Tuya bridge resolving a device id to a meter must only look among meters that are not decommissioned, or readings from a reused device could land on the old row.

### 8.4 Kafka topics

| Topic | Key | Producer | Consumer |
|---|---|---|---|
| `meter.readings.v1` | meter_id | simulator / Tuya bridge | telemetry |
| `energy.events.v1` | aggregate_id | outbox relay | vending (credit push), telemetry (cutoff, settlement, replacement), alerting |
| `meter.readings.v1.DLT` | meter_id | error handler | manual replay |

The outbox relay copies `correlation_id` into a Kafka header, `X-Correlation-Id`, not the payload. Consumers restore it into the MDC and clear it afterwards, so one top-up can be traced from the HTTP request through Kafka to the meter credit push. Retries and the DLT keep the header. It is never used for deduplication or authorisation.

### 8.5 Tenant onboarding

1. `POST /api/v1/units/{id}/invites` by the owning landlord. Refused with 409 `UNIT_OCCUPIED` if the unit has an active tenancy. Any earlier open invite for the unit is cancelled.
2. The response holds the code (`K7MPQ-2XR9T`): 10 characters without look-alikes, about 49 bits. It is shown only this once, stored only as a SHA-256 hash, works once and expires after 7 days. Case, spaces and dashes are ignored when it is typed.
3. The tenant calls `POST /api/v1/auth/register` with `inviteCode`. Its presence is what makes the account a TENANT: clients never send a role.
4. In one transaction: insert the user, lock the invite row (`SELECT ... FOR UPDATE`), insert the tenancy, mark the invite accepted. Redeeming requires an existing transaction (`Propagation.MANDATORY`). A bad code or a duplicate account leaves no user behind and an unused code still usable.
5. From M3-02a, a tenant who already has an account calls `POST /api/v1/tenancies/redeem` instead of registering, and keeps the same wallet.
6. `POST /api/v1/units/{id}/tenancy/end` ends the tenancy and frees the unit for a new invite.

## 9. API (v1)

All endpoints under `/api/v1`. JSON. Pagination via `page` (default 0) and `size` (1 to 100, default set per endpoint; beyond the limit is a 400, not clamped), returns `{ content, page, size, totalElements }`. Lists use a stable sort ending in `id`. Mutating money endpoints require an `Idempotency-Key` header. The full contract is published at `/v3/api-docs` and `/swagger-ui.html` (17.21).

**Auth**
| Method | Path | Role |
|---|---|---|
| POST | /auth/register | public (LANDLORD or TENANT via invite code) |
| POST | /auth/login | public |
| POST | /auth/refresh | public (refresh token) |
| POST | /auth/logout | authenticated |
| GET | /me | authenticated |
| GET | /me/tenancies | TENANT (M2-07) |
| POST | /me/password | authenticated |
| POST | /tenancies/redeem | TENANT (M3-02a) |

- `register` body: `email`, `phone`, `password` (at least 10 characters, at most 72 bytes), `fullName`, optional `inviteCode` (present means TENANT, absent means LANDLORD). Returns 201 with the user.
- `login` and `refresh` return `accessToken`, `tokenType` (`Bearer`), `expiresIn`, `refreshToken`, `refreshTokenExpiresIn` (seconds).
- `refresh` and `logout` bodies: `refreshToken`. `logout` revokes that session's token family and always returns 204, so it cannot probe which tokens exist. The access token stays valid until it expires.
- `/me/password` body: `currentPassword`, `newPassword`. Revokes every refresh token family, so a stolen session does not survive, then returns a fresh token pair so the caller stays signed in. A wrong current password is 422, not 401: clients treat 401 as an expired session. The new password follows the registration rules. Details in section 11.
- `/me/tenancies` returns `{ tenancies: [...] }`, active tenancies only, newest first. Each has `tenancyId`, `buildingId`, `buildingName`, `unitId`, `unitLabel`, `startsOn` and `meter` (`id`, `serialNumber`, `status`, `creditBalanceWh`, or null if the unit has no meter). Not paged, because a tenant has only a few; it is an object so paging or other fields can be added later without breaking clients. Credit reads 0 until purchases exist (M5-02).
- `/tenancies/redeem` body: `inviteCode`. Returns 201 with the tenancy. The same code rules and errors as registering with a code: 422 `INVALID_INVITE_CODE` for any unusable code, 409 `UNIT_OCCUPIED`.

**Property**
| Method | Path | Role |
|---|---|---|
| POST, GET | /buildings | LANDLORD |
| GET, PATCH | /buildings/{id} | LANDLORD (owner) |
| POST, GET | /buildings/{id}/units | LANDLORD (owner) |
| POST | /units/{id}/invites | LANDLORD (owner): creates tenant invite code |
| POST | /units/{id}/tenancy/end | LANDLORD (owner) |

- `PATCH /buildings/{id}` is partial: absent fields stay as they are, blank ones are a 400.
- `POST /units/{id}/invites` returns 201 with `code`, `unitId`, `expiresAt`. See 8.5.

**Meters and tariffs**
| Method | Path | Role |
|---|---|---|
| POST | /meters | LANDLORD: register meter |
| PUT | /meters/{id}/unit | LANDLORD: assign to unit |
| GET | /meters/{id} | LANDLORD (owner), TENANT (occupant) |
| POST | /meters/{id}/suspend, /resume | LANDLORD (owner) |
| POST | /meters/{id}/clear-tamper | LANDLORD (owner): TAMPER_SUSPECTED to the state its credit calls for, 409 from any other state (M7-02) |
| POST | /meters/{id}/replace | LANDLORD (owner): see 17.1 (M7-07) |
| GET | /meters/{id}/readings?from&to | owner, occupant |
| POST, GET | /buildings/{id}/tariffs | LANDLORD (owner): new version |
| POST | /buildings/{id}/tariffs/{versionId}/withdraw | LANDLORD (owner): withdraw a version before it starts, 409 once it has started or if already withdrawn (M7-04a) |

- `POST /meters` body: `serialNumber`, `gatewayType`, `externalDeviceId` (required for TUYA), optional `lowCreditThresholdWh`.
- `POST /meters/{id}/replace` takes the same body, for the new device. 201 with `replacedMeterId`, `meter` (the new meter, its credit loaded), `creditMovedWh` (below zero for a debt), `unbilledGap` and `unbilledSince`. Repeating it is a 409, since the old meter is already decommissioned.
- `PUT /meters/{id}/unit` body: `unitId`. Repeating it for the same unit is a no-op. 409 if the unit already has a meter or the meter is on another unit.
- `POST /buildings/{id}/tariffs` body: `rateKoboPerKwh`, optional `effectiveFrom` (default now), optional `planName` (used only by the building's first version, default `Standard`). `GET` returns versions newest first, each with an `active` flag and `withdrawnAt` (null unless withdrawn, 17.16). 409 if a version already starts at that moment.
- `GET /meters/{id}`: a former tenant, another tenant and another landlord all get 404.
- `GET /meters/{id}/readings` (M6-06): `from` and `to` are ISO-8601 instants, `from` included and `to` excluded. `to` defaults to now and `from` to a day before `to`. 400 if `from` is not before `to` or the range is longer than 31 days (about 44,600 readings at one a minute, so there is no paging). Returns `meterId`, the `from` and `to` used, and `readings` oldest first, each `readAt`, `registerWh`, `voltageDv`, `powerW` (both null if the device does not report them), `relayClosed`. Access as for `GET /meters/{id}`: the current tenant sees the meter's whole history in the range, readings from before their tenancy included.

**Wallet and payments**
| Method | Path | Role |
|---|---|---|
| GET | /wallet | TENANT |
| GET | /wallet/transactions | TENANT |
| POST | /wallet/top-ups | TENANT |
| GET | /wallet/top-ups/{id} | TENANT (owner) |
| POST | /webhooks/paystack | Paystack (signature verified) |

- `/wallet` returns the caller's own wallet: `balanceKobo`, `currency`, `updatedAt`. `/wallet/transactions` is paged (default size 20), newest first by `postedAt` then entry id, one row per journal entry that moved the wallet: `entryId`, `type`, `direction` (CREDIT is money in), `amountKobo` (positive), `referenceType`, `referenceId`, `description`, `postedAt`. An entry with several wallet lines shows once, with its net. There is no tenant id in either path: the wallet is the token's.
- `POST /wallet/top-ups` body `amountKobo` (₦100 to ₦1,000,000), header `Idempotency-Key` (required, at most 255 characters). 201 with `intentId`, `status`, `amountKobo`, `authorizationUrl`, `createdAt` for a new top-up; 200 with the same body for a repeat of the same key and amount, without calling Paystack again; 422 `IDEMPOTENCY_KEY_REUSED` for the same key with another amount. The intent is committed first, then Paystack is called outside any transaction, then a second transaction records the payment page. A repeat that arrives while the first is still at Paystack gets the intent as INITIATED, without a page. If Paystack refuses (4xx), the intent is FAILED and the answer is 502; if it times out or is down, the intent stays INITIATED, because the payment may exist there, and the answer is still 502.
- `GET /wallet/top-ups/{id}` returns the same body for the caller's own top-up; another tenant's, or an unknown id, is 404. While it is PAYMENT_PENDING, Paystack is asked first and the answer is settled by the webhook's rules (`TopUpSettlement`), so a tenant back from the payment page sees PAID even if the webhook is late. Any other status is answered from the database without a call. If Paystack cannot be asked, the stored status is returned with 200: the status is still true, and the webhook or the reconciliation job settles it later. A pending intent is never expired here; only the job does that (M4-05).

**Vending**
| Method | Path | Role |
|---|---|---|
| POST | /meters/{id}/purchases | TENANT (occupant) |
| GET | /meters/{id}/purchase-quote?amountKobo= | TENANT (occupant) (M5-03a) |
| GET | /meters/{id}/purchases | LANDLORD (owner), TENANT (occupant, own purchases) (M8-05a) |

- `POST /meters/{id}/purchases` body `amountKobo` (₦100 to ₦1,000,000, see 17), header `Idempotency-Key` (required, at most 255 characters). 201 with the receipt: `id`, `meterId`, `status`, `amountKobo`, `vatBasisPoints`, `vatKobo`, `feeKobo`, `netKobo`, `energyWh`, `tariffVersionId`, `createdAt`. 200 with the same body for a repeat of the same key, meter and amount; 422 `IDEMPOTENCY_KEY_REUSED` for the same key with another meter or amount. An amount that would buy 0 Wh at the building's price is 400. See 8.2.
- `GET /meters/{id}/purchase-quote?amountKobo=` (M5-03a) changes nothing and takes no lock. The same amount limits, access and meter rules as a purchase (404, 403 for a landlord, 422 `METER_NOT_OPERATIONAL`), and the same calculator. Returns `meterId`, `amountKobo`, `vatBasisPoints`, `vatKobo`, `feeKobo`, `netKobo`, `energyWh`, `rateKoboPerKwh` (the landlord's rate), `allInKoboPerKwh` (what the tenant pays per kWh with VAT and fee, `amountKobo × 1000 / energyWh` rounded half up; display only, never charged; null when the amount buys no energy, which a quote reports rather than refuses) and `tariffVersionId`. The price can change between a quote and a purchase; the purchase's receipt is what counts.
- `GET /meters/{id}/purchases?page=&size=` (M8-05a) lists receipts in the shape above, newest first (`createdAt`, then `id`), default size 20. It covers the meter and every other meter its unit has had, because a replaced meter's credit moved to the next (17.1); `meterId` says which. The landlord sees every purchase. The current tenant sees only their own, never an earlier occupant's, and a tenant who has left gets a 404 like any other stranger. Their past payments stay in `/wallet/transactions`.

**Alerts, reports, admin**
| Method | Path | Role |
|---|---|---|
| GET | /alerts | LANDLORD (own buildings) |
| POST | /alerts/{id}/acknowledge, /resolve | LANDLORD (owner) |
| GET | /reports/buildings/{id}/consumption?period | LANDLORD (owner) |
| GET | /reports/buildings/{id}/revenue?period | LANDLORD (owner) |
| GET | /admin/audit/verify | ADMIN: verifies hash chain |
| GET | /admin/ledger/trial-balance | ADMIN |

- `GET /alerts?status=&page=&size=` (M7-01) lists the landlord's alerts newest first (`raisedAt`, then `id`), all of them or one status; an unknown status is 400. Each alert has `id`, `meterId`, `type`, `severity`, `status`, `details`, `raisedAt`, `acknowledgedAt`, `resolvedAt`. Acknowledge moves OPEN to ACKNOWLEDGED; resolve moves OPEN or ACKNOWLEDGED to RESOLVED. Repeating either returns the alert unchanged (200), so a retried request is safe; acknowledging a resolved alert is 409 `ILLEGAL_STATE_TRANSITION`. Someone else's alert is 404.
- `GET /reports/buildings/{id}/consumption?period=` and `/revenue?period=` (M8-03): `period` is a month such as `2026-12`, default the current one; a month that has not begun, or before 2020-01, is 400. Both return `buildingId`, `period`, `from` (included), `to` (not included) and every unit of the building in label order, zeros included. Consumption has `consumedWh` in total and per unit. Revenue has `total` and per unit `revenue`, each with `purchases`, `energyWh`, `grossKobo`, `vatKobo`, `feeKobo`, `netKobo`, `refundedKobo` and `revenueKobo`. See 17.19.
- `/admin/ledger/trial-balance` returns one line per account type (`type`, `normalBalance`, `accounts`, `balanceKobo`), `debitNormalTotalKobo`, `creditNormalTotalKobo`, `imbalanceKobo` (debit side minus credit side), `accountsNotMatchingPostings`, `balanced` (both zero) and `generatedAt`. Every type is listed, even with no accounts. Read from one snapshot (REPEATABLE READ), so a posting committing mid-read cannot make it look wrong.
- `/admin/audit/verify` (M7-05) walks the chain from its first row in `seq` order, 500 rows a page, in one REPEATABLE READ snapshot. It returns `intact`, `rowsVerified`, `headHash` (the newest sound row's hash, or 64 zeros for an empty log), `checkedAt`, and for a broken chain the first bad row's `brokenAtSeq`, `brokenRowId` and `problem`: WRONG_PREVIOUS_HASH (a row removed, inserted or reordered) or HASH_MISMATCH (a row changed). It stops at the first break and logs it as an error. A broken chain is still 200: it is a finding, not a failed request. Rows cut off the end leave a shorter chain that still verifies, so `headHash` is worth keeping outside the database to compare against.

## 10. Error handling

A single `@RestControllerAdvice` maps exceptions to RFC 9457 `ProblemDetail`:

```json
{
  "type": "https://meterpay.theodomart.com/problems/insufficient-wallet-balance",
  "title": "Insufficient wallet balance",
  "status": 422,
  "detail": "Wallet balance is ₦1,200.00 but the purchase requires ₦2,000.00",
  "instance": "/api/v1/meters/6f1c.../purchases",
  "code": "INSUFFICIENT_WALLET_BALANCE",
  "traceId": "a1b2c3d4"
}
```

| Exception | Status | code |
|---|---|---|
| `MethodArgumentNotValidException`, `ConstraintViolationException` | 400 | VALIDATION_FAILED (with `errors[]` field list) |
| `InvalidRequestException` (rules only a service can check), malformed JSON | 400 | VALIDATION_FAILED |
| `AuthenticationException`, `InvalidCredentialsException`, `InvalidRefreshTokenException` | 401 | UNAUTHENTICATED |
| `AccessDeniedException` (wrong role) | 403 | FORBIDDEN |
| `ResourceNotFoundException`, unknown route | 404 | NOT_FOUND |
| Wrong HTTP method | 405 | METHOD_NOT_ALLOWED |
| Unacceptable `Accept` header | 406 | NOT_ACCEPTABLE |
| Unsupported `Content-Type` | 415 | UNSUPPORTED_MEDIA_TYPE |
| `IllegalStateTransitionException` | 409 | ILLEGAL_STATE_TRANSITION |
| `ConcurrencyFailureException`: a lost optimistic check, a lock timeout or a broken deadlock (after retries) | 409 | CONCURRENT_MODIFICATION |
| `DuplicateAccountException` (email or phone taken) | 409 | DUPLICATE_ACCOUNT |
| `DuplicateResourceException` (unit label, meter serial, meter assignment) | 409 | DUPLICATE_RESOURCE |
| `UnitOccupiedException` | 409 | UNIT_OCCUPIED |
| `IdempotencyConflictException` (same key, different body) | 422 | IDEMPOTENCY_KEY_REUSED |
| `InvalidInviteCodeException` (unknown, used, cancelled or expired, all alike) | 422 | INVALID_INVITE_CODE |
| `InvalidCurrentPasswordException` | 422 | INVALID_CURRENT_PASSWORD |
| `InsufficientWalletBalanceException` | 422 | INSUFFICIENT_WALLET_BALANCE |
| `MeterNotOperationalException` | 422 | METER_NOT_OPERATIONAL |
| `RateLimitExceededException` | 429 | RATE_LIMITED (+ `Retry-After`) |
| `PaymentGatewayException` | 502 | PAYMENT_GATEWAY_ERROR |
| `TemporarilyUnavailableException`: a price change while Redis is down (17.18). Nothing was saved | 503 | TEMPORARILY_UNAVAILABLE |
| anything else | 500 | INTERNAL_ERROR (no stack trace in body, logged with traceId) |

Ownership failures on another landlord's resources return 404, not 403, with the same body as a resource that does not exist, so resource IDs cannot be probed. 403 is only for the wrong role.

Failures inside the security filter chain never reach `@RestControllerAdvice`, so 401 and 403 are handed to Spring MVC's exception resolver and get the same problem detail, plus `WWW-Authenticate: Bearer` (`error="invalid_token"` for a bad token). Clients branch on `code`, so names must not change once released.

## 11. Security

- Passwords: BCrypt (strength 12; only the test profile lowers it, for speed). At least 10 characters. More than 72 bytes is refused, because BCrypt silently ignores the rest.
- Login: one message and exactly one BCrypt check for an unknown email, a wrong password and a disabled account (a dummy hash when the email is unknown), so neither the body nor the timing reveals which emails are registered.
- Access token: JWT, 15 minutes, HS256 secret from env (`JWT_SECRET`, at least 32 bytes, or the app refuses to start), claims `iss`, `sub`, `iat`, `exp`, `role` and no personal data. The algorithm is pinned to HS256, with 30 seconds of clock skew allowed.
- Refresh token: opaque random 256-bit, stored as SHA-256, 30 days from each rotation, rotated on every use. Reuse of a rotated token revokes the whole family, and that revocation is committed even though the request fails with 401. The row is locked during refresh, so of several concurrent uses exactly one succeeds and the rest count as reuse. A disabled user's family is revoked on their next refresh.
- Changing the password (M8-07) locks the user's row until commit. Login and refresh take a shared lock on it before they add a token, and login checks the hash again under that lock, so no session that started with the old password outlives the change. Both take the user's row before the token's, so they cannot deadlock. Access tokens already issued to other devices work until they expire, at most 15 minutes.
- Ownership checks live in services, not only in controllers: `OwnershipService` for buildings and units. A meter has its own `landlord_id`, checked in `MeterServiceImpl`. Role checks use `@PreAuthorize` on controllers.
- `/me` reloads the user, so a valid token for a disabled user gets 401 there. Other endpoints trust the token until it expires, at most 15 minutes, accepted for v1 (17.15).
- Invite codes: see 8.5.
- The first ADMIN: see 17.
- Paystack webhook: HMAC-SHA512 of the raw body with the secret key, compared in constant time. Endpoint excluded from JWT but rate limited and IP allowlist optional.
- Rate limits (Bucket4j + Redis, M8-01): login 5/min per IP+email, register 10/min and refresh 30/min per IP, password changes 5/min per user (a stolen access token must not be enough to guess the password), money endpoints (`POST /wallet/top-ups` and `POST /meters/{id}/purchases` together) 20/min per user, global 300/min per IP. Over a limit is 429 with `Retry-After`. Details in 17.17.
- No secrets in the repo. `.env.example` documents every variable.
- CORS (M9-02a): a script on another website may call `/api/**` only if its origin is in `CORS_ALLOWED_ORIGINS`. The list is empty by default, has no wildcards, and a malformed entry stops the app from starting. A request from any other origin is a 403 before it reaches an endpoint. The answer is decided ahead of the rate limit and the token check, so a browser app can read a 401 or a 429, and its `Retry-After`. No credentials are allowed, because tokens travel in the `Authorization` header and never in a cookie. Requests without an `Origin`, such as Paystack and the mobile apps, are not affected. Behind a TLS proxy `X-Forwarded-Proto` and `Host` must be passed on (M9-04), or Swagger UI on the API's own address looks like another website.

## 12. Observability

- `X-Correlation-Id` header accepted if it is 1 to 64 characters of `[A-Za-z0-9._-]`, otherwise replaced with a generated UUID (this blocks log injection). Put in MDC by a filter that runs before Spring Security, returned in responses, printed in every log line and included as `traceId` in problem details.
- JSON logs in prod profile. Payment logs always include `intentId` and `correlationId`.
- Metrics, scraped at `/actuator/prometheus` on the management port (17.20): `meterpay.payments.paid` (top-ups credited), `meterpay.vends.total` (purchases made, replays not counted), `meterpay.readings.ingested` (by `outcome`), `meterpay.readings.lag` (from when a meter took a reading to when it was stored), `meterpay.settlements` (tenancy ends settled, by `from`), `meterpay.ledger.imbalance` (kobo, 0 when the books balance), `meterpay.ledger.accounts.mismatched` (accounts whose balance has drifted from their postings). The ledger check runs every `meterpay.ledger.imbalance-check-interval` (default 5 minutes) and logs at ERROR when either is not 0, until alerting exists (M7).
- Counters move only after their transaction commits, so work rolled back and retried counts once.
- Actuator health on the management port: `/actuator/health` covers the database, Redis and Kafka, `/actuator/health/liveness` only the app itself, and `/actuator/health/readiness` the app and the database (17.20).

## 13. Testing strategy

| Layer | Tooling | What |
|---|---|---|
| Unit | JUnit 5, AssertJ | money/energy math, tariff calc, state machines, hash chain |
| Slice | `@WebMvcTest`, named `*Test` and run by Surefire because they need no Docker | controllers, validation, problem details |
| Integration | `@SpringBootTest` + Testcontainers (Postgres, Redis, Kafka), named `*IT`, run by Failsafe, sharing singleton containers | flows end to end, Flyway migrations, real constraints |
| External | WireMock | Paystack init, verify, failures, timeouts |
| Architecture | ArchUnit | rules in 5.2, each also run against deliberately broken fixtures to prove it fails |
| Concurrency | `ExecutorService` + `CountDownLatch` | 20 parallel purchases on one wallet never overdraw; double webhook credits once |

Coverage gate: JaCoCo fails the build below 75% line coverage on `serviceImpl`, `domain` and `ledger` packages (per package, so a weak one cannot hide behind the rest). Badge published in README.

Integration tests share one database and do not clean it up, so each test creates its own users with unique emails and phones, or rolls back.

Required named tests (portfolio evidence):
- `ConcurrentPurchaseIT.parallelPurchasesNeverOverdrawWallet`
- `PaystackWebhookIT.duplicateWebhookCreditsWalletOnce`
- `PaystackWebhookIT.invalidSignatureIsRejected`
- `LedgerInvariantTest.everyJournalEntryBalances`
- `TelemetryIT.duplicateReadingIsIgnored`
- `TelemetryIT.firstReadingSetsBaselineWithoutDeduction`
- `TelemetryIT.registerDecreaseRaisesTamperAlert`
- `CutoffIT.meterIsCutOffAtZeroAndRestoredAfterPurchase`
- `CutoffIT.creditExhaustedWhileSuspendedResumesToCutoff`
- `TenancySettlementIT.relayOpensBeforeSettlement`
- `TenancySettlementIT.unusedCreditRefundedNewestPurchaseFirst`
- `TenancySettlementIT.duplicateEndEventRefundsOnce`
- `TenancySettlementIT.settlesFromLastReadingAfterTimeout`
- `AuditChainTest.tamperedRowBreaksVerification`

## 14. Local run and deployment

- `docker compose up` starts Postgres, Redis, Kafka (KRaft) and the API in the `local` profile, with seed data (one landlord, one building, three units, three tenants, three simulated meters). The meter simulator runs inside the API, because it keeps the devices' state in memory. `JWT_SECRET` and `PAYSTACK_SECRET_KEY` must be in `.env`, or the API says which is missing and stops.
- The seed data (M9-02, `DemoDataSeeder`) is created at the first start in the `local` profile and nowhere else, because its password is in the README. It goes through the services, in one transaction. Wallets start empty: money only enters through a payment, so use a Paystack test card. With no credit, the three meters are cut off within about a minute, and a first purchase turns them on. If the demo landlord exists, a restart changes nothing.
- To run the API from source, start only the rest: `docker compose up -d postgres redis kafka`. Both use port 8080.
- After a code change, `docker compose up -d --build` rebuilds the image. Compose does not notice by itself.
- Profiles: `local` (simulator, Paystack test keys or WireMock stub; reads `.env`), `test` (fixed test JWT secret, BCrypt strength 4), `prod` (Tuya optional, JSON logs).
- Ports and secrets are configured in `.env`, copied from `.env.example`. `JWT_SECRET` has no default: generate one with `openssl rand -base64 48`. From M3-06a: `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PHONE`, `BOOTSTRAP_ADMIN_PASSWORD` (all or none).
- Dockerfile: multi-stage, layered jar, non-root user (10001) that can write nowhere in `/app`. It runs on a JRE, which has fewer modules than the JDK the tests run on (`jdk.random` is one it lacks), so start the image before a release. `.dockerignore` lets in only what the build needs, so `.env` cannot reach an image. Its healthcheck asks `localhost:8081/actuator/health/readiness`.
- Port 8080 is the API and the only port published or proxied. Port 8081 is actuator: `MANAGEMENT_ADDRESS` is `127.0.0.1` by default and `0.0.0.0` in a container, with the port left unpublished so only the Docker network reaches it (17.20).
- PostgreSQL 15 or later in every environment, because V10 uses `UNIQUE NULLS NOT DISTINCT`: an older server fails that migration. Local and test pin `postgres:16-alpine`, and production must match the same major version.
- Prod target: Oracle Always Free VM behind Nginx, subdomain `meterpay.theodomart.com`, Let's Encrypt.

## 15. Architecture decision records (docs/adr)

| ADR | Decision |
|---|---|
| 0001 | Modular monolith over microservices |
| 0002 | Money and energy as integer minor units |
| 0003 | Double-entry ledger instead of a balance column |
| 0004 | Transactional outbox instead of publishing to Kafka inside the transaction |
| 0005 | Tariff, VAT and fee rounding rules |
| 0006 | Two-layer credit enforcement (edge + cloud) |
| 0007 | Idempotency via DB unique constraint |
| 0008 | Hash-chained audit log |
| 0009 | MeterGateway abstraction and simulator |
| 0010 | Round VAT half up (supersedes the VAT rounding in 0005) |

## 16. Open design questions

Not decided yet. Each one needs a decision before the point named in the last column.

| Question | Why it matters | Needed by |
|---|---|---|
| Should a tenant see readings from before their tenancy began? `GET /meters/{id}/readings` (M6-06) shows the meter's history to its current tenant, so a new tenant can see the previous occupant's usage pattern. Tenancies start on a date, not an instant, so a cut at the start would need a rule for the move-in day. | Privacy of former tenants. | Before real tenants use the API |
| Should there be a `GET /meters` for landlords? | A landlord cannot list their meters without knowing the ids. | Landlord dashboard |
| Should invite codes be HMAC-hashed with a server secret? | About 49 bits under plain SHA-256 could be brute-forced offline from a leaked table inside the 7-day window. | Before launch |
| Should concurrent refreshes get a short grace window? | A mobile client that retries on a bad connection is treated as reuse and logged out. | Mobile client testing |
| Should `POST /tenancies/redeem` share the register limit? It accepts invite codes too, from anyone with a tenant account, and only the global 300/min per IP covers it. | A signed-in tenant can guess invite codes 30 times faster than someone registering. | Before launch |
| How long are meter readings kept? Partitions are created ahead (M6-01) but never dropped, and at one reading a minute a meter writes about 525,000 rows a year. | Storage on a small VM. Dropping a whole old partition is cheap, but readings back the readings endpoint, tamper evidence and disputes. | Before launch |
| Should LOW_CREDIT and CUTOFF alerts resolve themselves when a purchase restores the meter? Today every cycle of a tenant running low leaves open alerts until the landlord resolves them (17.12). | A busy building's alert list fills with alerts that need nothing done. | Landlord dashboard |

## 17. Recorded decisions

Decisions taken after the first version of this design. The sections they touch say what is built when.

1. **One meter row is one installation (M7-07).** A meter row never moves. A replacement, a move or a refurbished device is a new row, so no assignment history table is needed: `meters.assigned_at`, `decommissioned_at` and `tenancies` answer who had a meter when. Replacing means: take a final reading (or use the last known one if the meter is dead), decommission the old row, register the new one, and move the remaining credit with two ADJUSTMENT entries in one transaction, audited. Usage between a dead meter's last reading and its failure is never billed, so the transferred credit is slightly too high. That is accepted, and the gap is recorded in the alert's `details`.
    As built: the final reading is always the newest one the meter itself sent, never a figure the landlord types (decided by the developer), so a landlord cannot charge a tenant by entering a number. A meter silent for more than an hour (`meterpay.telemetry.replacement.gap-threshold`) counts as dead: `unbilledGap` is true and METER_REPLACED_UNBILLED_GAP (WARNING, landlord) is raised from the `MeterReplaced` event. `unbilledSince` is its newest reading, or when it was installed if it never reported. The old row keeps its `unit_id`, and the new one starts PROVISIONED on the same unit with the old low credit threshold unless the request gives one. Each ADJUSTMENT entry is referenced by the other meter, and a negative credit moves too, so a new meter is not a way out of a debt. The transaction locks the old meter's row, so a purchase racing it either commits first and is carried over, or gets 422. Refused with 409: a meter on no unit, one already replaced, a SUSPENDED one (the new meter would quietly lift the suspension, so resume it first), and one with a PENDING settlement (17.10), whose credit belongs to the tenant who left. If the tenancy ended but its event has not been read yet, the settlement finds and settles the new meter. Because credit can have been bought on a replaced meter, the refund at tenancy end works through the tenant's purchases on every meter the unit has had. The service lives in `telemetry`, since `meter` may not depend on the credit ledger or on settlements. The supply consumer group `telemetry-replacement` then pushes the moved credit to the new device, with the old meter's id as the reference, and closes its relay.
2. **A tenant can hold tenancies over time, and money follows the person (M3-02, M3-02a).** One user may have many tenancies, with one active tenancy per unit. Each tenant user has one wallet, created at registration rather than at tenancy start. A logged-in tenant joins another unit with `POST /tenancies/redeem`. A user has one role, so a landlord who also rents needs a separate tenant account in v1.
3. **The first ADMIN comes from the environment (M3-06a).** Never through `/auth/register`. At startup, if no admin exists and `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_PHONE` and `BOOTSTRAP_ADMIN_PASSWORD` are all set, the admin is created. If none is set, nothing happens. If only some are set, startup fails. The password is never logged. There is no `POST /admin/users` in v1: one admin is enough. The action is logged at first and audited from M7-04.
4. **A tenant finds their meter through `GET /me/tenancies` (M2-07).** It returns each active tenancy with building, unit label and, when the unit has one, meter id, serial, status and credit. It lives in the `meter` module, which already depends on `property`; the reverse would create a cycle. `/me` stays about identity only.
5. **Every outbox event carries a correlation ID (M5-01).** See 6.2 and 8.4.
6. **The tenant pays the platform fee (M5-03).** As in 6.4: the fee comes out of the amount paid, so it reduces the energy, and the landlord's income is the net. Changing this later changes the calculator, the posting recipe and landlords' income.
7. **A purchase is ₦100 to ₦1,000,000 (M5-03).** The same bounds as a top-up. On top of that, an amount that would buy 0 Wh at the building's price is refused, so a tenant is never charged for nothing. VAT or a fee that rounds to 0 is left out of the journal entry, because a posting must move more than zero.
8. **The simulator is switched by a property (M5-05).** `SimulatedMeterGateway` runs when `meterpay.gateway.simulator.enabled` (`METER_SIMULATOR_ENABLED`) is true: on in `local` and `test`, and set on the demo deployment, which has no real meters. It is off by default, so a `prod` start with neither it nor Tuya has no `MeterGateway` and fails at startup instead of running without a way to reach meters.
9. **Suspending leaves the power on (M5-05).** Suspend only blocks purchases: no relay command on suspend or resume, so it cannot be used to cut off a tenant who has paid. Readings keep deducting while a meter is suspended and the zero-credit cutoff still applies, so credit reaching 0 opens the relay. Resume goes to CUTOFF when credit is 0 or less (7.2). The relay is not a safety isolator: maintenance needs physical isolation at the breaker.
10. **Ending a tenancy settles the meter (M6-08).** Ending a tenancy writes a `TenancyEnded` outbox event, and its consumer opens the relay. The meter settles on the first reading with `relay_closed = false` or `read_at` after the end time; if none arrives within 6 hours it settles on the last known reading and raises an alert. Settlement deducts the final consumption, then refunds the remaining credit to the tenant's wallet as one REFUND journal entry, idempotency key `tenancy-end:{tenancyId}`. It works through the tenant's purchases on that meter newest first, refunding each purchase's net, VAT and fee shares in proportion, rounded down; the fee is refunded too because the tenant paid it (17.6). The meter ends CUTOFF with credit 0, so a vacant unit stays off (see 16 for powering one). Withdrawing wallet money to a bank is out of scope for v1.
    As built (M6-08): the consumer (group `telemetry-settlement`, earliest offset) records a PENDING `meter_settlements` row, then opens the relay; a unit without a meter has nothing to settle. The final reading is settled in its own transaction, after its consumption is billed, with the meter row and then the settlement row locked; the 6-hour job (`meterpay.telemetry.settlement.*`, checked every 5 minutes) locks them in the same order, so the two cannot settle one tenancy twice. The credit is brought to 0 with one ADJUSTMENT credit entry referenced by the tenancy. Credit beyond the tenant's purchases on the meter (an earlier adjustment) is removed without a refund, and a negative credit (energy used past zero before the relay opened) is written off with an ADJUSTMENT and logged, not charged to the wallet. The REFUND entry credits the wallet and debits the landlord's revenue, VAT payable and fee revenue by their shares, leaving out a share that rounds to 0. Every settlement writes `MeterSettled` (`meterId`, `tenancyId`, `settledFrom`, `refundKobo`, `refundedWh`, `endedAt`, `occurredAt`) in its transaction; a TIMEOUT one raises a SETTLED_WITHOUT_FINAL_READING alert (M7-01) and is logged at WARN. An ACTIVE or LOW_CREDIT meter then moves to CUTOFF through the usual rule and its `MeterCutoff` event, which finds the relay already open.
11. **A vacant unit stays off in v1 (M6-08).** After settlement a meter is CUTOFF with credit 0, and only a purchase by a new active tenant restores power. A landlord who needs power in a vacant unit for repairs or viewings uses the unit's breaker: there is no landlord supply command and no landlord-paid credit in v1. Either would need its own design for who pays for the energy.
12. **Alerts come from events and belong to the meter's landlord (M7-01).** The alerting consumer (group `alerting`, earliest offset, its own retry: 1 s doubling to 30 s, 8 tries) reads `energy.events.v1` and raises LOW_CREDIT from `LowCredit`, CUTOFF from `MeterCutoff` and SETTLED_WITHOUT_FINAL_READING from a `MeterSettled` with `settledFrom` TIMEOUT. A malformed event or an unknown meter is given up at once and logged as an error. Alerts are never deleted and do not resolve themselves: a LOW_CREDIT alert stays open after the tenant buys until the landlord resolves it (see 16). The ledger check (6.3) is not an alert row, since alerts are a landlord's view of their meters: it alerts through its gauge, `meterpay.ledger.imbalance`, and an ERROR log. Telling tenants is notifications' job (M7-03).
13. **Tamper rules (M7-02, decided by the developer).** A falling register and consumption while CUTOFF after the relay was reported open move an operational meter to TAMPER_SUSPECTED and raise a CRITICAL alert. A meter in service (not PROVISIONED or DECOMMISSIONED) with no reading for 6 hours only raises READING_GAP (WARNING): power and network outages are common and are not tampering. A job (`meterpay.alerting.reading-gap.*`, every 15 minutes) raises it, keyed by the meter and its newest reading's time, so one silence is one alert. A suspected meter keeps billing and accepts purchases, and the zero-credit cutoff still applies (7.2). The meter's landlord clears it with `POST /meters/{id}/clear-tamper`; the alert stays for the landlord to resolve. Clearing is audited (15).
14. **Notifications are a port with a logging sender (M7-03).** `NotificationSender.send(Notification)` takes one message to one user: `recipientId`, `audience` (LANDLORD or TENANT), `topic` (the alert type), `subject`, `message`, `alertId`. It names the user, not an address, so an email or SMS adapter resolves contact details itself and none travel with the message or reach a log. v1 has one sender, which logs each message; an adapter replaces that bean. A new alert is notified after its transaction commits (a Spring transactional event inside alerting, not a domain event): the landlord for every WARNING and CRITICAL alert, the unit's current tenant for LOW_CREDIT and CUTOFF, the two they can act on by buying. LOW_CREDIT does not go to the landlord. Delivery is at most once: a crash between the commit and the send loses the message, and a redelivered event finds its alert already raised and sends nothing, which is better than a repeated SMS. One failed message is logged and does not stop the others.
15. **Audit log (M7-04, scope and disabled users decided by the developer).** `AuditService.record` appends inside the caller's transaction (MANDATORY), so an action and its record commit or roll back together. A writer takes one transaction-scoped advisory lock, reads the newest hash, and inserts; the lock serializes audited writes until commit, so callers record last. Recorded: what people do (meter registered, assigned, suspended, resumed, replaced, tamper cleared; tariff version created; invite created, tenancy started and ended; energy purchased) and money the system moves (top-up paid, tenancy settled, both with a null actor), and the admin bootstrap. Automatic meter moves caused by readings (LOW_CREDIT, CUTOFF, TAMPER_SUSPECTED) are not audited: their outbox events and alerts record them, and auditing them would put ingestion behind the lock. Payloads hold ids, amounts and states, never passwords, tokens, invite codes or contact details. Canonical JSON for the hash: keys sorted, no whitespace, numbers as written; times are ISO-8601 UTC truncated to microseconds, as TIMESTAMPTZ stores them, so a row read back hashes the same. Disabling a user is not immediate in v1: access tokens are trusted until they expire (15 minutes), and only `/me` and refresh reload the user, so no request pays for a lookup. Revisit when an admin endpoint to disable users exists.
16. **Withdrawing a tariff version (M7-04a).** `POST /buildings/{id}/tariffs/{versionId}/withdraw` returns the version with `withdrawnAt` set. A version that is not one of the landlord's building's versions, or reached through another building, is 404. The guarded UPDATE is the whole rule, and a CHECK (`withdrawn_at < effective_from`) repeats it in the database. The withdrawal is audited before the UPDATE, an exception to recording last (15): waiting for the audit lock after the UPDATE could carry an uncommitted withdrawal past the version's start while purchases still saw it standing. So the time is read once the lock is held, and a refusal rolls the record back. The list keeps withdrawn versions, newest effective date then newest created first, each with `withdrawnAt`, so a replacement at the same moment shows above the one it replaced. A withdrawn version is never active.
17. **Rate limiting (M8-01, register and refresh limits and the Redis rule decided by the developer).** Each limit is a token bucket per subject: it holds a minute's worth of requests and refills evenly, so a burst up to the limit passes, then one request comes back every 1/n of a minute, and `Retry-After` says when. That means up to twice the limit can pass in the first minute of a steady attack, and the limit itself from then on. The count is shared by every instance of the app.
    When Redis cannot be reached, requests are let through unlimited and an error is logged: tenants must be able to buy power, and the price is that logins can be guessed freely during an outage. After a failure Redis is left alone for 5 seconds, so an outage costs one slow request (1 s at most, 2 s to connect) every 5 seconds and not one per request. The app also starts without Redis.
    The global limit is checked before authentication, so requests with a bad token count. Health probes use the management port, which has no limit (17.20). The other limits are checked in the controllers once the body has passed validation. Every login counts, not only failed ones, under the normalised email, and a replayed `Idempotency-Key` counts as a request. Bucket keys hold a SHA-256 of the IP, email or user id, never the value itself, and expire shortly after the bucket is full again. An IPv6 client is limited by its /64 network, since one customer holds all of it.
    The client's IP is the connection's. Behind a reverse proxy `FORWARD_HEADERS_STRATEGY=native` is required (M9-04), or all clients share the proxy's 300 a minute; anywhere else it must stay off, or a client could choose its own IP through `X-Forwarded-For`.
18. **Tariff caching (M8-02, the Redis rule decided by the developer).** One entry per building, kept 5 minutes: the version in force and every standing one that starts within the next 10. A scheduled price starts without anything being written, so there is nothing to evict it then; the reader picks the latest version that has started instead. The VAT rate is still read from the database every time (8.2). A building with no price is not cached.
    A price change does not delete the entry. Just before its transaction commits it writes a marker over it, which stands for 10 seconds. While it stands readers use the database and cannot store (`SET NX`), so a reader that loaded the old price just before the commit cannot put it back just after, as it could after a plain delete.
    If Redis cannot be reached, prices are read from the database, so tenants can still buy, but adding or withdrawing a version is refused with 503 and nothing is saved: a change that could not drop the cached price could charge tenants the old one, or a withdrawn one, once Redis is back. After a failed read the cache is left alone for 5 seconds, as in 17.17, because a purchase holds its meter's lock while it looks up the price. What remains is a Redis that loses a marker it had accepted, by a crash or failover; then an old price can live on for the rest of its 5 minutes.
19. **Reports (M8-03).** A month runs from midnight to midnight in Lagos (6.1). Consumption is the energy deducted from credit (CONSUMPTION entries), dated when it was deducted, not when the meter read it: those entries never change, so neither does a finished month. Use that was never billed, such as before a first reading or after a register fell, is not in it, and neither is credit carried to a new meter or refunded.
    Revenue follows the ledger: it counts when energy is bought, not when it is used. `netKobo` is the landlord's share of the month's purchases, `refundedKobo` the landlord's share of refunds at tenancy ends settled in the month, and `revenueKobo` the difference, which is below zero when more was refunded than sold. Added up over all of a landlord's buildings and months, it equals their LANDLORD_REVENUE account. A unit's figures include the meters replaced on it (17.1).
    `reporting` has no tables and no SQL: each module adds up its own rows behind its service interface (5.2 rule 2), and the report joins the totals by unit. That is a fixed number of queries however many units there are, in one REPEATABLE READ snapshot.
20. **Actuator on a private port (M8-04).** Health and metrics are served only on `management.server.port` (8081), with no login, and listen on this machine or the Docker network. The public port (8080) answers 404 for everything under `/actuator`, and Nginx proxies only 8080. A scraper cannot use a login here: an access token lasts 15 minutes. The network is the protection instead, so 8081 must never be published, and the app refuses to start if both ports are the same. Only `health`, `info` and `prometheus` are exposed, so even a mistake there cannot reveal configuration or change anything.
    Readiness depends on the database alone. Without Redis the API still serves (17.17, 17.18), and without Kafka its events wait in the outbox (8.4), so taking it out of service for either would turn a partial outage into a full one. Both still show as DOWN on `/actuator/health`, which is for people and alerts, not for routing traffic. Liveness depends on nothing outside the app: restarting it does not repair a database.
21. **API documentation (M8-05).** The OpenAPI document is generated from the code wherever the code already knows the answer: the role from `@PreAuthorize`, the units from the field names (ADR-0002), and the common errors from the method itself (401 without `@SecurityRequirements`, 403 with a role, 404 with an id in the path, 409 for a write, 400, 429 and 500). `@ApiErrors` on an endpoint adds only what is particular to it. Every error response uses the one `Problem` schema, with an example per `code`. A test asks the running app whether each endpoint needs a token and compares the documented statuses with the enums, so the document cannot quietly fall behind.
