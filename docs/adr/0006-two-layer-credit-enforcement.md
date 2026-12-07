# ADR-0006: Two-layer credit enforcement (edge and cloud)

- **Status:** Accepted
- **Date:** 2026-12-04
- **Related:** DESIGN §7.2, §8.2 step 5, §8.3 steps 4 to 6, §17.9; plan M5-04, M5-05, M6-04, M6-05; ADR-0004
  (outbox), ADR-0007 (idempotency), ADR-0009 (MeterGateway and simulator)

## Context

A tenant pays before using electricity, so something must stop the supply when the paid energy is used up. Two
places can do that.

- **The meter (edge).** A prepaid meter holds a credit register in its own firmware and opens its relay when the
  register reaches zero. It does this with no network, at the moment the energy runs out.
- **The platform (cloud).** Readings arrive on Kafka (§8.3), each one is billed against the meter's balance on
  `meters`, and the platform can command the relay through `MeterGateway`.

Neither is enough alone. Meters in Nigerian buildings lose connectivity, so a cloud-only cutoff stops working exactly
when the link is down, and supply keeps flowing unbilled. An edge-only cutoff leaves the platform blind: it cannot
enforce a rule the meter does not know (a landlord's suspension, a tariff change, a tampered register), and a vendor
whose firmware does not enforce prepayment, or a smart plug used as a meter, would give free power.

Both layers also have to agree on money. The balance a tenant sees, the ledger, refunds at the end of a tenancy (§17.10)
and the landlord's reports all need one number, and the meter's register lags behind it and can be lost or reset.

## Decision

**Enforce credit in both places, and make the cloud balance the record.**

- **Edge:** every purchase is pushed to the device as energy (`pushCredit(device, energy, purchaseId)`, M5-05). The
  purchase id is the reference, so a retried push is applied once. The device's own firmware enforces its register.
- **Cloud:** every stored reading is billed in the transaction that stored it (M6-04): a CONSUMPTION credit entry with a
  name-based reference per reading, so one reading is billed once. When the balance reaches 0 or less, an ACTIVE or
  LOW_CREDIT meter moves to CUTOFF and `MeterCutoff` is written to the outbox in the same transaction (M6-05).
- **The relay is commanded after the commit, never inside it.** The supply consumer reads `MeterCutoff` and calls
  `setRelay(OPEN)`; the credit push consumer closes the relay for a purchase that brought a meter back from CUTOFF. Both
  retry with backoff.
- **One rule decides the relay:** the supply is allowed unless the meter is CUTOFF or DECOMMISSIONED, or SUSPENDED and
  either cut off before the suspension or out of credit since (`Meter.supplyAllowed`, §17.9). The supply consumer and
  the credit push each re-read the meter after their command and reverse it if the rule now says otherwise, so the relay
  converges on the cloud's answer whatever order the two commands land in.
- **The cloud balance on `meters` is the record.** The device register is a copy that may lag or disagree. Billing,
  refunds and what the tenant sees come from the cloud balance and its credit entries only.

## Alternatives considered

- **Edge only.** Simplest, and real prepaid meters already do it. Lost: suspension and tamper rules, any meter type
  whose firmware does not enforce credit, and a balance the platform can trust. A meter with a reset register would
  supply power the platform never sees billed.
- **Cloud only, no credit on the device.** One balance, no copy to keep in step. Lost: enforcement while the meter is
  offline, which is when it matters most; supply would run on until the link came back, and a tenant could take power
  by unplugging the network.
- **Command the relay inside the reading's transaction.** Fewer moving parts, but a slow or failed device call would
  hold the transaction open, block the partition's ingestion and roll back billing that was correct. A committed
  CUTOFF whose relay command failed would also be indistinguishable from one whose command succeeded.
- **Device register as the record.** It is what the tenant's hardware shows, but it is lost on a device swap, reset by
  some firmware, not readable for every vendor, and cannot carry a ledger.

## Consequences

- A meter can go below zero. Between the reading that crosses zero and the relay opening, and while a cutoff command
  is retried, the tenant keeps drawing. That energy is billed: the balance goes negative and the next purchase pays it
  back first. The debt is bounded by one reading interval plus the retry time.
- Two balances exist and may disagree. Nothing reconciles them yet; the cloud wins every dispute. When a meter keeps
  reporting consumption while CUTOFF, the tamper rule (M7-02) raises an alert rather than trusting either side silently.
- Relay commands must stay idempotent and order-safe. A new adapter has to keep `setRelay` harmless when repeated, and
  any new caller of `setRelay` must re-read the meter afterwards like the two consumers do.
- If the supply consumer gives up, the meter stays CUTOFF in the cloud with its power on. The error is logged and the
  debt keeps being billed; there is no automatic repair yet.
- The simulator keeps a credit register and applies pushes once, but does not run the register down or open its own
  relay at zero. The edge layer is tested only for the push and its idempotency (`CreditPushIT`); cutoff is tested
  through the cloud layer (`CutoffIT`).

## Revisit when

- A real adapter (M9-05) reports the device register: compare it with the cloud balance and alert on drift.
- Cutoffs given up on appear in the logs: add a periodic job that re-applies `supplyAllowed` to every meter's relay.
- Negative balances grow beyond one reading interval of consumption in practice: shorten the reading interval or cut
  off at a small positive margin instead of at zero.
- The simulator is used to demonstrate offline behaviour: make it run its register down and open its relay at zero.
