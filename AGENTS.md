# Tactiweave development rules

## Scope

Edit production source code by default. Change tests, resources, build files, CI, or documentation only when the task explicitly calls for them or the requested behavior requires them. Keep repository development rules in this file and the README player-facing. Report progress and verification in the handoff. Preserve unrelated work and commit, publish, or push only on explicit request.

## Internal contracts

- Internal versioning is prohibited in every form. This applies to save data, checkpoints, configuration, content and rule definitions, network payloads and channels, handshakes, and admission or execution gates. Do not encode a version in a field, constant, identifier, suffix, type name, hash, or feature flag.
- Every change to an internal contract is a breaking change. Update its owners, producers, and consumers together. Support only the current contract. Do not negotiate versions, detect legacy formats, migrate old data, supply historical defaults, or maintain parallel codecs or compatibility paths.
- Validate the current data before applying it. If a save or configuration cannot be read, preserve the original and report the error. Keep operation identity, ordering, and freshness checks tied to actual runtime state. Never use them to identify a contract revision.

## Module boundaries

- Keep platform-independent domain and application logic in Java 17 `common`. The application layer may depend on the domain layer. Each Minecraft target owns its loader, networking, rendering, and Mixin integration and produces its own artifact. Dedicated-server entry points must load only server-available classes.
- The core must compile and start independently. Content packs own concrete character options, equipment mappings, spells, effects, mob behavior, and their presentation. Each pack declares its own mod identity, dependencies, and resources. Ship first-party packs as loader-discoverable nested JARs through the same registration and validation path as external packs. Give each resource one owner.
- The core owns action allowances, multi-step execution, and atomic reservation, settlement, and release of costs. Content packs define resource limits, turn grants, extra attacks, and rest and recovery policies.
- Each ability grant identifies its source. Revoking one source removes only its contribution. Possessing a matching resource or satisfying an AI target preference cannot grant an ability. Previews and execution use the same targeting and movement rules and retain the selected target and grant through approach.

## State and execution

- Encounters own membership, initiative, turns, and action allowances. Character state owns selections, prepared abilities, resources, and effect instances. Each process owns its phases, clock, checkpoint, and release. Minecraft owns live entities, inventories, and world state. Settle combat values through the public CombatNexus API and count modifiers already reflected in effective attributes exactly once.
- Players and AI share ability discovery, validation, authorization, and execution. Derive player identity from the connection. Recheck the actor, ability source, target, and current state at submission, after approach, and before applying world effects. Bound request sizes and cumulative query and pathfinding work. Use bounded snapshots for queries and previews. Clients display confirmed outcomes and discard stale replies after world changes, disconnects, or deselection.
- Repeating an operation ID with the same payload returns its recorded result. Reject conflicting payloads. Charge accepted costs once. On interruption, retain committed effects and release unconfirmed reservations. An unknown outcome retains its evidence and prevents automatic replay or refund.
- Link each debit and world-effect receipt to the operation and step that produced it. Refund only a proven reversible debit. World writes and separate saved records can complete independently. Reconcile their evidence on recovery and retain any recorded roll or result. A failed client notification cannot undo a committed action.
- If a required content pack is missing, preserve the affected records and block execution for actors and encounters that depend on them. Keep unrelated actors usable. Revalidate the preserved state when the dependency returns.
- Validate the complete content catalog before exposing it. Bind each member to the applicable rules at encounter start or admission. Preserve those bindings, remaining allowances, outstanding reservations, and the order and remaining time of deferred work across merges, unloads, and recovery. Persist checkpoint values and resume only when the required entities and regions are available.
- Track encounter membership separately from simulation scope. Advance managed environmental work after entity turns while allowing ordinary physics and synchronous world responses to continue.
- Give each managed effect a single clock and settlement owner. CombatNexus owns effect layers and their remaining time. Tactiweave advances the bound clock on the affected member's turn boundary and releases it on departure. Content packs define periodic rules. Preserve the next pending step when work exceeds the tick budget. Client animations may advance independently of authoritative duration.

## Verification

Verify a change at the lowest layer that can observe the outcome. Use common tests for rules, target tests for codecs, loader GameTests for world interaction, and real clients for input, camera, and multiplayer behavior. Verify cross-process recovery by restarting a dedicated server on the same save with the current build. Keep checks that detect observable contract or architectural regressions. Avoid assertions tied solely to source layout, object reuse, or presentation details.

For packaging changes, inspect the actual release JAR for loader metadata, nested packs, and test fixture isolation. Verify both core-only and bundled startup. Build targets serially when they share common output. Report the verification commands, results, and remaining coverage gaps.
