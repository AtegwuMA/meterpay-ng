# ADR-0009: MeterGateway abstraction and simulator

- **Status:** Accepted
- **Date:** 2026-12-03
- **Related:** DESIGN §4, §7.2, §8.2 step 5, §8.3, §17.8, §17.9; plan M5-04, M5-05, M6-02, M6-05, M9-05; ADR-0004
  (outbox), ADR-0006 (two-layer enforcement)

## Context

MeterPay sells prepaid electricity, so the backend must tell a physical meter two things: how much energy it may
deliver, and whether its relay should be open or closed. Real meters differ by vendor (Tuya smart meters, STS token
meters, others), each with its own API, identifiers and failure modes.

At the same time, the project is built and demonstrated without real meters. Every flow that touches a meter (a
purchase, a cutoff, a restore) has to run end to end in development, in tests and on the demo deployment, and the tests
must be deterministic. A Tuya integration is optional and comes last (M9-05), if at all.

Commands to meters are also retried: the credit push consumer runs with backoff, and the outbox delivers at least once
(ADR-0004). A command applied twice must not credit twice.

## Decision

**All meter commands go through one port, `MeterGateway`, in its own `gateway` module. A simulator implements it
until a real adapter exists.**

- The port has two commands: `pushCredit(device, energy, referenceId)` and `setRelay(device, OPEN | CLOSED)`. A
  `MeterDevice` carries the meter id, its gateway type and the vendor's device id, so the gateway never reads the meter
  module's tables and each adapter addresses devices its own way.
- **Idempotency is part of the contract.** A credit push with a reference already applied changes nothing (the purchase
  id is the reference), and setting the relay to its current state is harmless. Real prepaid meters behave the same way
  with one-time tokens.
- The port has no read side. Real meters report state through readings (§8.3), so the cloud balance on `meters` stays
  the record and the device register is a copy that may lag behind it.
- `SimulatedMeterGateway` holds each device's credit register, relay (CLOSED until told otherwise) and applied
  references in memory. It refuses a meter of any other gateway type rather than pretend to drive it. It runs only when
  `meterpay.gateway.simulator.enabled` is true (§17.8): on in `local` and `test` and on the demo deployment, off by
  default, so a `prod` start with neither the simulator nor Tuya fails at startup instead of running unable to reach
  meters.
- The simulator exposes `state(meterId)` on its class, not on the port, for tests and the reading simulator (M6-02),
  which must respect the relay.

## Alternatives considered

- **Call the vendor API directly from vending and telemetry.** Couples the money flow to one vendor's SDK and makes
  every test need a vendor stub. Swapping vendors would touch the purchase path.
- **No simulator; WireMock a vendor API in tests.** Tests would assert on HTTP calls rather than on what the meter now
  holds, and local development and the demo would have no meter behaviour at all.
- **Simulator as a separate process speaking a vendor protocol.** More realistic, but another service to run and
  deploy for a portfolio demo, and its state would still be fake.
- **Simulator selected by Spring profile only (as first built in M5-04).** A `prod` deployment without Tuya would have
  had no gateway, and the demo deployment has no real meters. A property keeps the profiles for environments and
  lets each deployment choose its gateway.
- **Pass a bare meter id to the gateway.** The gateway would have to read the meter module's tables to learn the
  vendor and device id, breaking the module boundary (ArchUnit).

## Consequences

- Purchases, cutoffs and restores are tested end to end without hardware: `CreditPushIT` drives a purchase through the
  outbox and Kafka to the simulated device and checks its register and relay.
- Callers may retry freely, and adapters must keep the idempotency promise. A new adapter needs a test that a repeated
  reference is applied once, as `SimulatedMeterGatewayTest.aRetriedPushIsAppliedOnce` does.
- Simulator state is per instance and lost on restart. With more than one instance, a device's commands could land on
  different instances. Acceptable for a demo: the cloud balance remains correct and is what billing uses.
- Today only one implementation can be active. When a Tuya adapter arrives alongside the simulator, a router choosing
  the adapter by `gatewayType` takes the `MeterGateway` role.
- The relay is a supply control, not a safety isolator (§17.9).

## Revisit when

- A second real vendor is added, or a site mixes meter types: introduce the router and per-adapter retry rules.
- Real devices can reject a command for a reason a retry will not fix (an unknown device, a full register): add a
  gateway exception type that the credit push treats as not retryable.
- The demo needs simulated devices to survive restarts or run on several instances: persist simulator state.
