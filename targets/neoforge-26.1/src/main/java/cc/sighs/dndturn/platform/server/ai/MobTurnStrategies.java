package cc.sighs.dndturn.platform.server.ai;

import cc.sighs.dndturn.platform.server.entity.BodyDistance;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;

import cc.sighs.dndturn.domain.ai.AiMemory;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.platform.server.character.EncounterContentCache;
import net.minecraft.world.phys.Vec3;

import cc.sighs.dndturn.application.planning.BudgetedScan;
import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.actor.ActorSnapshot;
import cc.sighs.dndturn.domain.ai.AiAffordance;
import cc.sighs.dndturn.domain.ai.AiDecisionContext;
import cc.sighs.dndturn.domain.ai.AiPlanner;
import cc.sighs.dndturn.domain.ai.AiRuntimeState;
import cc.sighs.dndturn.domain.ai.PerceptionSnapshot;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.fact.ActorFacts;
import cc.sighs.dndturn.domain.fact.FactSlice;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.budget.AbilityWorkBudget;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.fact.MinecraftFactProviders;
import cc.sighs.dndturn.platform.server.actor.MinecraftSnapshotCapture;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;

/** Strategies propose values only. Execution, resources and navigation belong to the shared PLAN. */
public final class MobTurnStrategies {
    public interface Facts {
        MobDefinition definition(UUID encounter, Mob actor);
        MinecraftSnapshotCapture snapshots();
        long actorRevision(UUID actor);
        UUID continuity(UUID encounter, UUID actor);
        long planClock();
        boolean takeAbilityWork(UUID actor, UUID encounter, AbilityWorkBudget.Work work);
    }
    public interface TurnCommands {
        boolean recovering(UUID encounter);
        boolean runningIn(UUID encounter);
        boolean controlFault(UUID actor);
        Entity resolve(UUID actor);
        UUID mobOperation(UUID actor);
        void observeMobMovement(Mob actor, UUID operation);
        void endCurrentTurn(UUID encounter, UUID operation, long version);
        void submit(LiveActorContext actor, UUID encounter, UUID operation, long version, ActionIntent intent);
    }

    private record TargetSample(PerceptionSnapshot.ObservedActor perception, boolean hostile,
                                List<AiDecisionContext.Option> options) {}
    static AiDecisionContext capture(LiveActorContext actor, StateView state,
                                        OperationRecord.Result previous, EncounterAuthority engine, Facts facts) {
        actor = facts.snapshots().context(actor.body());
        return capture(actor, state, previous, engine, new Capture(actor, state, facts, Map.of()),
            new AiRuntimeState(actor.id(), actor.instance(), state.round(), 0, null), facts);
    }
    private record Dependencies(UUID instance, long version, FactSlice facts,
                                net.minecraft.world.phys.Vec3 position, UUID target,
                                List<List<GrantEvidence>> sources, long actorRevision) {}
    private static Dependencies dependencies(LiveActorContext actor, StateView state, Facts facts) {
        var target = ((Mob)actor.body()).getTarget();
        return new Dependencies(actor.instance(), state.version(), MinecraftFactProviders.capture(actor, ActorFacts.DECISION), actor.body().position(),
            target == null ? null : target.getUUID(), cc.sighs.dndturn.platform.server.action.AbilityExecutors.all().stream()
                .map(behavior -> AbilityAdapterRegistry.facts(behavior.id()).checkedSources(actor)).toList(),
            facts.actorRevision(actor.id()));
    }
    public record Sound(UUID continuity, ActionIntent.Point origin, long turn, long sequence) {
        public Sound {
            Objects.requireNonNull(continuity);
            Objects.requireNonNull(origin);
            if (turn < 0 || sequence < 1) throw new IllegalArgumentException("sound evidence");
        }
        boolean audible(Entity entity, long now, UUID token) {
            return continuity.equals(token) && now >= turn && now - turn <= 1
                    && entity.distanceToSqr(origin.x(), origin.y(), origin.z()) <= 1;
        }
    }

    public record Knowledge(UUID continuity, AiMemory memory, Map<UUID, Sound> sounds) {
        public Knowledge {
            Objects.requireNonNull(continuity);
            Objects.requireNonNull(memory);
            sounds = Map.copyOf(sounds);
            if (sounds.size() > 128) throw new IllegalArgumentException("auditory memory bound");
        }
    }

    private static long turn(LiveActorContext actor) {
        return actor.state().clocks().getOrDefault(cc.sighs.dndturn.domain.effect.EffectDefinition.Clock.TURN_START, 0L);
    }

    private static final class Capture {
        final UUID actor;
        final Dependencies dependencies;
        final ActorSnapshot snapshot;
        final BudgetedScan<UUID, TargetSample> scan;
        final Map<UUID, Sound> sounds;
        final Set<UUID> sensed;
        Capture(LiveActorContext actor, StateView state, Facts facts, Map<UUID, Sound> sounds) {
            this.sounds = sounds;
            var port = MovementPorts.find((Mob)actor.body());
            sensed = port == null ? Set.of() : port.port().sensedThroughTerrain(actor, state);
            this.actor = actor.id(); this.dependencies = dependencies(actor, state, facts);
            this.snapshot = facts.snapshots().capture(actor, state);
            scan = new BudgetedScan<>(state.members().keySet().stream().sorted().toList(), 4096);
        }
    }
    private static AiDecisionContext capture(LiveActorContext actor, StateView state,
                                        OperationRecord.Result previous, EncounterAuthority engine, Capture capture, AiRuntimeState runtime, Facts facts) {
        var mob = (Mob) actor.body();
        var service = facts;
        var definition = facts.definition(state.id(), mob);
        var senses = definition.senses();
        boolean complete = capture.scan.advance(() -> service.takeAbilityWork(actor.id(),
            state.id(), AbilityWorkBudget.Work.CANDIDATE), id -> {
            if (id.equals(actor.id())) return null;
            var entity = actor.level().getEntity(id);
            if (!(entity instanceof net.minecraft.world.entity.LivingEntity living) || !living.isAlive()) return null;
            boolean current = mob.getTarget() == living;
            double gap = BodyDistance.squared(mob.getBoundingBox(), living.getBoundingBox());
            boolean blind = senses.blindsight() > 0 && gap <= senses.blindsight() * senses.blindsight();
            boolean trueSight = senses.truesight() > 0 && gap <= senses.truesight() * senses.truesight();
            boolean dark = senses.darkvision() > 0 && gap <= senses.darkvision() * senses.darkvision();
            var sound = capture.sounds.get(id);
            boolean heard = senses.sound() && sound != null && sound.audible(living, runtime.round(), facts.continuity(state.id(), id));
            boolean scented = senses.sound() && mob.distanceToSqr(living) <= 16
                    && actor.state().runtime().effects().values().stream().anyMatch(e ->
                            e.remaining() == 1 && e.definition().tags().contains("dndturn:scent"));
            boolean visible = senses.sound() ? heard || scented : capture.sensed.contains(id) || (blind || !senses.blindOutside()
                    && (trueSight || !living.isInvisible())) && mob.hasLineOfSight(living);
            String sensor = capture.sensed.contains(id) ? "dndturn:terrain" : heard ? "dndturn:sound" : scented ? "dndturn:scent" : blind ? "dndturn:blindsight" : trueSight
                    ? "dndturn:truesight" : dark ? "dndturn:darkvision" : "dndturn:line_of_sight";
            // A native commitment does not reveal the target's new position through walls.
            if (!visible) {
                var known = runtime.memory().known(id, runtime.round());
                if (known == null) return null;
                var last = known.observation(); var point = last.evidence().lastKnownPosition();
                var evidence = new PerceptionSnapshot.Evidence(point, runtime.round() - known.observedRound(),
                        last.evidence().sensor(), last.evidence().confidence(), last.evidence().relations(), last.evidence().sequence());
                double distance = mob.position().distanceToSqr(new net.minecraft.world.phys.Vec3(point.x(), point.y(), point.z()));
                return new TargetSample(new PerceptionSnapshot.ObservedActor(id, false, current, last.player(),
                        false, distance, distance, evidence), false, List.of());
            }
            if (!current) {
                double follow;
                try { follow = capture.dependencies.facts().read(ActorFacts.DECISION, ActorFacts.FOLLOW_EFFECTIVE); }
                catch (FactSlice.MissingFact unavailable) { return null; }
                if (mob.distanceToSqr(living) > follow * follow) return null;
            }
            var aim = new ActionIntent.Target(ActionIntent.TargetKind.ENTITY, state.region().dimension(), id, null, -1, 0, 0, 0);
            var options = cc.sighs.dndturn.platform.server.ability.AbilityQueries.forActor(actor).discover(actor, capture.snapshot, state, aim).stream()
                .map(o -> new AiDecisionContext.Option(id, o.binding(),
                    o.availability() == cc.sighs.dndturn.platform.server.ability.AbilityQueries.Availability.EXECUTABLE
                        || o.availability() == cc.sighs.dndturn.platform.server.ability.AbilityQueries.Availability.APPROACH_REQUIRED,
                    AiDefinitions.SEMANTICS.get(o.binding().id(), o.binding().version()), o.intent(),
                    o.availability() == cc.sighs.dndturn.platform.server.ability.AbilityQueries.Availability.APPROACH_REQUIRED, 0))
                // An equipped/specialized ranged action keeps priority over the universal melee fallback.
                .sorted(Comparator.comparingInt(o -> o.semantics().contains(AiAffordance.RANGED) ? 0 : 1)).toList();
            var relations = new HashSet<PerceptionSnapshot.Relation>();
            if (mob.isAlliedTo(living)) relations.add(PerceptionSnapshot.Relation.ALLY);
            if ((engine.isHostile(state.id(), actor.id(), id) || engine.isHostile(state.id(), id, actor.id()))) relations.add(PerceptionSnapshot.Relation.HOSTILE);
            var position = living.position();
            return new TargetSample(new PerceptionSnapshot.ObservedActor(id, visible, current,
                living instanceof ServerPlayer, mob.canAttack(living), mob.distanceToSqr(living),
                BodyDistance.squared(mob.getBoundingBox(), living.getBoundingBox()),
                new PerceptionSnapshot.Evidence(new ActionIntent.Point(position.x, position.y, position.z), 0,
                        sensor, 1, relations, heard ? sound.sequence() : 0)),
                (engine.isHostile(state.id(), actor.id(), id) || engine.isHostile(state.id(), id, actor.id())), options);
        });
        if (!complete) throw new ActionFailure(ActionFailure.Code.EVALUATION_DEFERRED,
            ActionFailure.Retry.REFRESH_AND_REPROPOSE, "AI discovery retained its cursor for the next server tick");
        var samples = capture.scan.results();
        var depleted = definition.actions().stream().filter(action ->
                actor.state().persistent().resources().getOrDefault(action.rechargeKey(), 0.0) > 0)
                .map(cc.sighs.dndturn.domain.mob.MobAction::id).collect(java.util.stream.Collectors.toSet());
        ActionIntent movement = null;
        if (MovementPorts.find(mob) != null && !mob.isPassenger()
                && !mob.hasControllingPassenger() && state.members().get(actor.id()).movementTicks() > 0) {
            var track = samples.stream().map(TargetSample::perception)
                    .filter(t -> !t.visible() && t.distanceSquared() > 1
                            && t.evidence().relations().contains(PerceptionSnapshot.Relation.HOSTILE)
                            && (engine.isHostile(state.id(), actor.id(), t.id()) || engine.isHostile(state.id(), t.id(), actor.id())))
                    .min(Comparator.comparingLong((PerceptionSnapshot.ObservedActor t) -> t.evidence().sequence()).reversed()
                            .thenComparingDouble(PerceptionSnapshot.ObservedActor::distanceSquared)
                            .thenComparing(PerceptionSnapshot.ObservedActor::id)).orElse(null);
            if (previous == null && track != null) {
                var point = track.evidence().lastKnownPosition();
                var cell = cc.sighs.dndturn.platform.spatial.MinecraftCoordinates.cell(
                        net.minecraft.core.BlockPos.containing(point.x(), point.y(), point.z()));
                movement = new ActionIntent("dndturn:move", 1, ActionIntent.Capability.MOVE,
                        new ActionIntent.Target(ActionIntent.TargetKind.GROUND, state.region().dimension(), null, cell, -1, 0, 0, 0),
                        GrantEvidence.basic());
            } else if (!senses.sound()) movement = MovementPorts.require(mob).port().opportunity(actor, state, previous);
        }
        var options = new ArrayList<>(samples.stream().flatMap(t -> t.options().stream()).toList());
        var visible = samples.stream().map(TargetSample::perception).filter(PerceptionSnapshot.ObservedActor::visible)
                .limit(32).toList();
        if (visible.size() > 1) {
            int estimates = 0;
            for (int i = 0; i < options.size() && estimates < 64; i++) {
                var option = options.get(i);
                if (!option.available() || option.approach() || !option.semantics().contains(AiAffordance.AREA)) continue;
                estimates++;
                int benefit = AbilityAdapterRegistry.facts(option.intent()).areaBenefit(actor, option.intent(), visible);
                if (benefit != 0) options.set(i, new AiDecisionContext.Option(option.target(), option.binding(),
                        true, option.semantics(), option.intent(), false, benefit));
            }
        }
        if (capture.snapshot.abilities().stream().anyMatch(b -> b.targets().contains(ActionIntent.TargetKind.SELF))) {
            var self = new ActionIntent.Target(ActionIntent.TargetKind.SELF, state.region().dimension(), null, null, -1, 0, 0, 0);
            for (var o : cc.sighs.dndturn.platform.server.ability.AbilityQueries.forActor(actor)
                    .discover(actor, capture.snapshot, state, self)) {
                if (o.availability() == cc.sighs.dndturn.platform.server.ability.AbilityQueries.Availability.EXECUTABLE)
                    options.add(new AiDecisionContext.Option(actor.id(), o.binding(), true,
                            AiDefinitions.SEMANTICS.get(o.binding().id(), o.binding().version()), o.intent(), false, 0));
            }
        }
        return new AiDecisionContext(capture.snapshot, AiDefinitions.definition(capture.snapshot.definition(), mob),
            state.phase(), state.members().get(actor.id()).action(), state.region().dimension(),
            new PerceptionSnapshot(samples.stream().map(TargetSample::perception).toList()),
            samples.stream().filter(TargetSample::hostile).map(t -> t.perception().id()).collect(java.util.stream.Collectors.toSet()),
            options,
            movement, runtime, definition, depleted);
    }
    private MobTurnStrategies() {}
    public static void freeze() { AiDefinitions.freeze(); MovementPorts.freeze(); }
    /** Bounded decision memory, not a resource balance. Reset on owner, instance or turn changes. */
    public static final class Decisions {
        private final Facts facts;
        private long decisionCursor;
        private long soundSequence;
        private final Map<UUID, Knowledge> knowledge = new HashMap<>();

        public void restore(Map<UUID, Knowledge> saved) {
            knowledge.clear();
            knowledge.putAll(saved);
            soundSequence = saved.values().stream().flatMap(k -> k.sounds().values().stream())
                    .mapToLong(Sound::sequence).max().orElse(0);
        }

        public Map<UUID, Knowledge> snapshot(EncounterAuthority engine) {
            prune(engine);
            return Map.copyOf(knowledge);
        }

        private void prune(EncounterAuthority engine) {
            knowledge.entrySet().removeIf(entry -> {
                var encounter = engine.encounterOf(entry.getKey());
                return encounter == null || !entry.getValue().continuity().equals(facts.continuity(encounter, entry.getKey()));
            });
        }

        private Knowledge known(UUID encounter, UUID actor) {
            var token = facts.continuity(encounter, actor);
            if (token == null) throw new IllegalStateException("AI participant content unavailable");
            var old = knowledge.get(actor);
            if (old != null && old.continuity().equals(token)) return old;
            if (old == null && knowledge.size() >= 4096) throw new IllegalStateException("AI_MEMORY_LIMIT");
            return new Knowledge(token, AiMemory.empty(), Map.of());
        }

        public boolean heard(StateView state, Entity source, Vec3 origin, int radius) {
            if (radius <= 0 || !state.members().containsKey(source.getUUID()) || !source.isAlive()) return false;
            var token = facts.continuity(state.id(), source.getUUID());
            if (token == null) return false;
            boolean changed = false;
            for (var id : state.members().keySet()) {
                if (id.equals(source.getUUID()) || !(source.level().getEntity(id) instanceof Mob listener)
                        || !listener.isAlive() || listener.distanceToSqr(origin) > (double)radius * radius
                        || facts.continuity(state.id(), id) == null || !facts.definition(state.id(), listener).senses().sound())
                    continue;
                var old = known(state.id(), id);
                var sounds = new HashMap<>(old.sounds());
                var now = turn(facts.snapshots().context(listener));
                sounds.values().removeIf(s -> now - s.turn() > 1);
                if (sounds.size() >= 128 && !sounds.containsKey(source.getUUID()))
                    sounds.remove(Collections.min(sounds.entrySet(), Comparator.comparingLong(e -> e.getValue().sequence())).getKey());
                sounds.put(source.getUUID(), new Sound(token, new ActionIntent.Point(origin.x, origin.y, origin.z), now,
                        soundSequence = Math.incrementExact(soundSequence)));
                knowledge.put(id, new Knowledge(old.continuity(), old.memory(), sounds));
                changed = true;
            }
            return changed;
        }
        private static boolean observed(Mob mob, StateView state, TurnCommands commands) {
            for (UUID id : state.members().keySet()) {
                if (!(commands.resolve(id) instanceof ServerPlayer player) || !player.isAlive() || player.isSpectator()
                        || player.level() != mob.level()) continue;
                Vec3 direction = mob.getEyePosition().subtract(player.getEyePosition()).normalize();
                if (player.getViewVector(1.0F).dot(direction) > 0.5 && player.hasLineOfSight(mob)) return true;
            }
            return false;
        }
        public Decisions(Facts facts) { this.facts = Objects.requireNonNull(facts); }

        private record Proposal(UUID actor, UUID instance, long version, UUID operation, ActionIntent intent) {}
        private final Map<UUID, AiRuntimeState> turns = new HashMap<>();
        private final Map<UUID, Proposal> proposals = new HashMap<>();
        private final Map<UUID, AiRuntimeState.Waiting> waits = new HashMap<>();
        private final Map<UUID, Capture> captures = new HashMap<>();
        private final Map<UUID, Set<ActionIntent>> rejected = new HashMap<>();
        public void retain(Set<UUID> ids) {
            if (ids.isEmpty()) knowledge.clear();
            turns.keySet().retainAll(ids);
            proposals.keySet().retainAll(ids);
            waits.keySet().retainAll(ids);
            captures.keySet().retainAll(ids);
            rejected.keySet().retainAll(ids);
        }
        public ActionIntent next(LiveActorContext actor, StateView state, EncounterAuthority engine) {
            var old = turns.get(state.id());
            var evidence = known(state.id(), actor.id());
            long currentTurn = turn(actor);
            if (old == null || !old.actor().equals(actor.id()) || !old.instance().equals(actor.instance()) || old.round() != currentTurn) {
                old = new AiRuntimeState(actor.id(), actor.instance(), currentTurn, 0, null, evidence.memory());
                turns.put(state.id(), old);
                rejected.remove(state.id());
                proposals.remove(state.id());
                waits.remove(state.id());
                captures.remove(state.id());
            }
            long now = facts.planClock();
            var waiting = waits.get(state.id());
            if (waiting != null && now < waiting.until()) throw deferredWait();
            if (old.count() >= 8) throw new IllegalStateException("AI_DECISION_LIMIT");
            var previous = old.operation() == null ? null : engine.resultFor(state.id(), old.operation());
            if (old.operation() != null && (previous == null || previous.outcome() == OperationRecord.Outcome.UNKNOWN
                || previous.outcome() == OperationRecord.Outcome.PARTIAL || previous.outcome() == OperationRecord.Outcome.INTERRUPTED)) return null;
            if (previous != null && previous.outcome() == OperationRecord.Outcome.REJECTED) {
                var failed = previous.snapshot().intent();
                if (failed == null) return null;
                rejected.computeIfAbsent(state.id(), id -> new HashSet<>()).add(failed);
            }
            var cached = proposals.get(state.id());
            if (cached != null && cached.actor.equals(actor.id()) && cached.instance.equals(actor.instance())
                && cached.version == state.version()) return cached.intent;
            proposals.remove(state.id());
            var pending = captures.get(state.id());
            if (pending == null || !pending.actor.equals(actor.id()) || !pending.dependencies.equals(dependencies(actor, state, facts))) {
                pending = new Capture(actor, state, facts, evidence.sounds());
                captures.put(state.id(), pending);
            }
            var definition = AiDefinitions.definition(pending.snapshot.definition(), (Mob)actor.body());
            var input = capture(actor, state, previous, engine, pending, old, facts);
            var excluded = rejected.get(state.id());
            if (excluded != null) {
                var remaining = input.options().stream().filter(o -> !excluded.contains(o.intent())).toList();
                input = new AiDecisionContext(input.actor(), input.definition(), input.phase(), input.actionAvailable(),
                        input.dimension(), input.perception(), input.hostile(), remaining,
                        excluded.contains(input.movementOpportunity()) ? null : input.movementOpportunity(),
                        input.runtime(), input.mob(), input.depleted());
            }
            var memory = old.memory().remember(input.perception(), currentTurn, state.version());
            knowledge.put(actor.id(), new Knowledge(evidence.continuity(), memory, evidence.sounds()));
            turns.put(state.id(), new AiRuntimeState(old.actor(), old.instance(), old.round(), old.count(), old.operation(), memory));
            var decision = AiPlanner.decide(input);
            DebugDiagnostics.log("MOB_DECISION", () -> "actor=" + actor.id() + " instance=" + actor.instance()
                + " encounter=" + state.id() + " version=" + state.version() + " round=" + state.round()
                + " strategy=" + definition.id() + "@" + definition.version()
                + " decision=" + decision.getClass().getSimpleName()
                + (decision instanceof AiPlanner.Propose proposal ? " " + DebugDiagnostics.intent(proposal.intent()) : ""));
            captures.remove(state.id());
            if (decision instanceof AiPlanner.Wait wait) {
                int total = (waiting == null ? 0 : waiting.total()) + wait.ticks();
                if (total > 100) throw new IllegalStateException("AI_WAIT_LIMIT");
                waits.put(state.id(), new AiRuntimeState.Waiting(Math.addExact(now, wait.ticks()), total));
                throw deferredWait();
            }
            var intent = decision instanceof AiPlanner.Propose proposal ? proposal.intent() : null;
            if (intent != null) proposals.put(state.id(), new Proposal(actor.id(), actor.instance(), state.version(), UUID.randomUUID(), intent));
            return intent;
        }
    public void advance(MinecraftServer server, EncounterAuthority engine, TurnCommands commands) {
        if (!server.isSameThread()) throw new IllegalStateException("AI requires server thread");
        if (server.tickRateManager().isFrozen()) return;
        retain(engine.encounterIds());
        prune(engine);
        var decisionOrder = new ArrayList<>(engine.encounterIds());
        decisionOrder.sort(UUID::compareTo);
        if (!decisionOrder.isEmpty()) java.util.Collections.rotate(decisionOrder, -(int)Math.floorMod(decisionCursor++, decisionOrder.size()));
        for (UUID encounterId : decisionOrder) {
            if (commands.recovering(encounterId) || commands.runningIn(encounterId)) continue;
            var state = engine.stateView(encounterId);
            if (state.phase() == EncounterPhase.ENVIRONMENT || state.current() == null) continue;
            if (!(commands.resolve(state.current()) instanceof Mob mob) || commands.controlFault(mob.getUUID())) continue;
            var leased = commands.mobOperation(mob.getUUID());
            if (leased != null) { commands.observeMobMovement(mob, leased); continue; }
            if (engine.hasPendingOperations(encounterId)) continue;
            if (!facts.takeAbilityWork(mob.getUUID(), encounterId, AbilityWorkBudget.Work.AI)) continue;
            ActionIntent decision;
            try {
                for (UUID ignored : state.members().keySet())
                    if (!facts.takeAbilityWork(mob.getUUID(), encounterId, AbilityWorkBudget.Work.CANDIDATE)) throw new ActionFailure(ActionFailure.Code.EVALUATION_DEFERRED, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "AI work budget exhausted");
                var traits = facts.definition(encounterId, mob).passives();
                decision = traits.contains(MobDefinition.Trait.GAZE_REQUIRED) && !observed(mob, state, commands)
                        ? null : next(facts.snapshots().context(mob), state, engine);
            }
            catch (RuntimeException failure) {
                DebugDiagnostics.log("MOB_DECISION_FAILURE", () -> "actor=" + mob.getUUID()
                    + " encounter=" + encounterId + " failure=" + ActionFailure.classify(failure) + " reason=" + failure.getMessage());
                if (failure instanceof ActionFailure deferred && deferred.code() == ActionFailure.Code.EVALUATION_DEFERRED) continue;
                decision = null;
            }
            if (decision == null) {
                commands.endCurrentTurn(encounterId, UUID.randomUUID(), state.version());
            } else {
                UUID operation = operation(state);
                try {
                    commands.submit(facts.snapshots().context(mob), encounterId, operation, state.version(), decision);
                    if (engine.encounterIds().contains(encounterId)) submitted(state, operation);
                } catch (ActionFailure deferred) {
                    if (deferred.code() != ActionFailure.Code.EVALUATION_DEFERRED) throw deferred;
                    // No root was accepted. Preserve this turn's decision allowance for a later tick.
                }
            }
        }
    }
        private static ActionFailure deferredWait() {
            return new ActionFailure(ActionFailure.Code.EVALUATION_DEFERRED,
                ActionFailure.Retry.REFRESH_AND_REPROPOSE, "AI observation wait");
        }
        public UUID operation(StateView state) { return proposals.get(state.id()).operation; }
        public void submitted(StateView state, UUID operation) {
            var old = turns.get(state.id());
            turns.put(state.id(), old.submitted(operation));
            proposals.remove(state.id());
        }
    }
}
