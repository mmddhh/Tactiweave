package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Kind;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Outcome;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Result;
import cc.sighs.dndturn.platform.network.EncounterProtocol.EncounterState;
import cc.sighs.dndturn.platform.network.JournalProtocol;
import cc.sighs.dndturn.platform.network.JournalProtocol.Entry;
import cc.sighs.dndturn.platform.network.JournalProtocol.Hit;
import cc.sighs.dndturn.platform.network.JournalProtocol.Segment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** A subscriber's position in the immutable result ledger. Commit the new cursor only after sending. */
record JournalProjection(UUID encounter, long session, int limit, int cursor,
                         Map<UUID, Integer> moves, Set<UUID> detailedAttacks) {
    private static final int RECENT_RESULTS = 128;
    private static final int SCAN_LIMIT = 64;
    private static final Pattern ACTION_ID = Pattern.compile("[a-z0-9_./:-]+");

    static JournalProjection subscribed(EncounterState state, JournalProjection previous) {
        // The primary keeps its history prefix when a merge advances the session sequence.
        if (previous != null && previous.encounter.equals(state.encounterId()) && previous.cursor <= state.resultCount()
                && (previous.session == state.sessionSequence() || state.resultCount() - previous.cursor <= RECENT_RESULTS))
            return new JournalProjection(previous.encounter, state.sessionSequence(), state.resultCount(),
                previous.cursor, previous.moves, previous.detailedAttacks);
        return new JournalProjection(state.encounterId(), state.sessionSequence(), state.resultCount(),
            Math.max(0, state.resultCount() - RECENT_RESULTS), Map.of(), Set.of());
    }

    record Page(JournalProjection next, List<Entry> entries) {}

    Page read(EncounterAuthority engine, UUID viewer) {
        if (cursor == limit) return new Page(this, List.of());
        var page = engine.resultPage(encounter, cursor, Math.min(limit - cursor, SCAN_LIMIT));
        var costs = new HashMap<>(moves);
        var detailed = new HashSet<>(detailedAttacks);
        var entries = new ArrayList<Entry>();
        int next = cursor;
        for (Result result : page.results()) {
            next++;
            var entry = project(engine, viewer, result, costs, detailed);
            if (entry != null) entries.add(entry);
            if (entries.size() == JournalProtocol.PAGE_SIZE) break;
        }
        return new Page(new JournalProjection(encounter, session, limit, next, Map.copyOf(costs), Set.copyOf(detailed)),
            List.copyOf(entries));
    }

    private Entry project(EncounterAuthority engine, UUID viewer, Result result,
                          Map<UUID, Integer> costs, Set<UUID> detailed) {
        var operation = result.snapshot();
        UUID id = operation.operationId();
        Kind kind = operation.kind();
        int movement = 0;
        if (kind == Kind.MOVE) {
            int previous = costs.getOrDefault(id, result.step() == 0 ? 0 : -1);
            movement = previous < 0 ? -1 : previous + result.actualMovementTicks();
            if (result.terminal()) costs.remove(id);
            else if (costs.size() < SCAN_LIMIT || costs.containsKey(id)) costs.put(id, movement);
        }
        if (!result.terminal() || result.outcome() == Outcome.ACCEPTED) return null;
        boolean own = viewer.equals(operation.owner());
        if (!own && result.outcome() == Outcome.REJECTED && result.damageTrace() == null) return null;
        boolean completed = result.outcome() == Outcome.COMPLETED;
        UUID parentId = operation.parentId();
        switch (kind) {
            case DAMAGE -> {
                // Melee and arrows attach the final roll to ATTACK. Monster combos instead publish
                // a separate roll per DAMAGE child. Never count the parent and child as two hits.
                if (parentId != null) {
                    var parent = engine.resultFor(encounter, parentId);
                    if (parent != null && parent.damageTrace() != null) return null;
                    var cause = parent == null ? engine.pendingOperation(encounter, parentId) : parent.snapshot();
                    if (cause != null && cause.kind() == Kind.ATTACK && detailed.size() < SCAN_LIMIT)
                        detailed.add(parentId);
                }
            }
            case ATTACK -> {
                if (detailed.remove(id) || !completed && parentId != null && result.damageTrace() == null) return null;
            }
            case PLAN -> {
                // Successful steps already describe the action. A failed plan also covers failures
                // before a step was admitted and carries the authoritative failure/retry codes.
                if (completed && result.failure().code() == ActionFailure.Code.NONE) return null;
                kind = operation.intent().executionKind();
            }
            case NATIVE_EFFECT, ENVIRONMENT, TRIGGERED -> {
                if (completed) return null;
            }
            case MOVE, PLACE, BREAK, USE_ITEM, USE_BLOCK -> {
                if (!completed && parentId != null && movement == 0) return null;
            }
            default -> {}
        }
        var intent = switch (operation.kind()) {
            case ATTACK, DAMAGE, PLACE, BREAK, USE_ITEM, USE_BLOCK -> engine.operationIntent(encounter, id);
            default -> operation.intent();
        };
        String action = intent == null ? "" : intent.parameters().getOrDefault("action", "");
        if (!action.isEmpty() && !ACTION_ID.matcher(action).matches()) action = "";
        // Only the requester receives private failure diagnostics. The shared view uses typed facts.
        String reason = own && !completed ? result.reason().substring(0, Math.min(160, result.reason().length())) : "";
        UUID actor = kind == Kind.DAMAGE && operation.source() != null ? operation.source() : operation.owner();
        float damage = operation.kind() == Kind.DAMAGE || operation.kind() == Kind.ATTACK ? result.actualDamage() : 0;
        return new Entry(id, actor, operation.target(), kind, intent == null ? "" : intent.behaviorId(),
            result.outcome(), reason, result.failure().code(), result.failure().retry(), movement, damage,
            hit(result.damageTrace()), action);
    }

    private static Hit hit(DamageTrace trace) {
        if (trace == null) return null;
        var evidence = trace.evidence();
        return new Hit(trace.rollMode(), trace.firstDie(), trace.secondDie(), trace.selectedDie(), trace.rollTotal(),
            trace.targetArmorClass(), trace.hit(), trace.critical(), trace.tacticalDamage(), trace.absorptionLoss(),
            evidence == null ? DamageTrace.Stage.UNKNOWN : evidence.stage(), evidence == null ? null : evidence.save(),
            evidence == null ? List.of() : evidence.segments().stream().map(s -> new Segment(s.component().type(),
                s.rolled(), s.applied(), s.immune(), s.resisted(), s.vulnerable())).toList(),
            evidence == null ? 0 : evidence.shieldBlockedContribution(), trace.toughnessReduction());
    }
}
