package cc.sighs.dndturn.platform.server.action;
import cc.sighs.dndturn.platform.server.damage.SurvivalRules;
import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator;
import cc.sighs.dndturn.domain.encounter.operation.CausalEvent;
import cc.sighs.dndturn.domain.encounter.operation.Intervention;
import cc.sighs.dndturn.platform.server.damage.BodyTargets;
import cc.sighs.dndturn.domain.actor.TriggeredAbilityInvocation;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DefenseProfile;
import cc.sighs.dndturn.platform.server.character.SaveService;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.domain.fact.RuleFacts;
import cc.sighs.dndturn.domain.resolution.AttackProfile;
import cc.sighs.dndturn.domain.resolution.AttackResolution;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.domain.resolution.RuleResolver;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.character.EncounterContentCache;
import cc.sighs.dndturn.platform.server.character.PlayerArmorRules;
import cc.sighs.dndturn.platform.server.damage.DamageReceivers;
import cc.sighs.dndturn.platform.server.damage.MeleeAdapters;
import cc.sighs.dndturn.platform.server.damage.TacticalDamageContext;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController;
import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** Executes attacks and explicit turn actions through the shared rule authority and observed world effects. */
public final class CombatActionExecution implements cc.sighs.dndturn.platform.server.damage.DamageAttempt {
    public interface Outcomes {
        void enterOutcome();
        void exitOutcome();
        int outcomeDepth();
        void flushWorldOutcome();
        void stop(UUID encounter);
    }
    public interface Host {
        long clock();
        boolean knockback(UUID encounter);
        boolean admitIntruder(UUID attacker, UUID target);
        ActionExecutionCoordinator executions();
        ProjectileOrigin origin(UUID actor);
        void swing(LivingEntity actor, UUID encounter, UUID operation, net.minecraft.world.InteractionHand hand);
        OperationRecord.Snapshot operationSnapshot(UUID operationId, UUID parentId, UUID encounterId,
            UUID owner, UUID source, UUID target, long tick, long version, GridCell sourceCell,
            GridCell targetCell, OperationRecord.Kind kind);
        void sync(StateView state);
        Entity resolve(UUID id);
    }
    private static final Logger LOGGER = LogUtils.getLogger();
    private final MinecraftServer server;
    private final EncounterAuthority engine;
    private final ActorStateAuthority actorStates;
    private final MovementExecutionCoordinator movement;
    private final VanillaEffectRoundController vanillaEffects;
    private final DamageResolution damageResolution;
    private final TriggeredAbilities triggers;
    private final Outcomes outcomes;
    private final Host host;
    public CombatActionExecution(MinecraftServer server, EncounterAuthority engine, ActorStateAuthority actorStates,
            MovementExecutionCoordinator movement, VanillaEffectRoundController vanillaEffects, DamageResolution damageResolution,
            TriggeredAbilities triggers, Outcomes outcomes, Host host) {
        this.server = server; this.engine = engine; this.actorStates = actorStates; this.movement = movement;
        this.vanillaEffects = vanillaEffects; this.damageResolution = damageResolution; this.triggers = triggers;
        this.outcomes = outcomes; this.host = host;
    }

    private DamageTrace.DamageEvidence damageEvidence(Entity actor, StateView state,
            DamageTrace.Stage stage, TacticalDamageContext.HurtObservation observed,
            List<DamageTrace.EquipmentChange> changes) {
        return DamageResolution.damageEvidence(actor, state, stage, observed, changes,
            host.origin(actor.getUUID()), host.knockback(state.id()));
    }
    /** Run due reactions after the preceding operation closes and before the next AI submission. */
    public void settleTurnStart(UUID encounter) {
        if (engine.hasPendingOperations(encounter)) return;
        var state = engine.stateView(encounter);
        UUID owner = state.current();
        if (state.phase() == EncounterPhase.ENVIRONMENT || owner == null
                || !(host.resolve(owner) instanceof LivingEntity actor) || !actor.isAlive()) return;
        if (!actorStates.pendingTurnStart(owner)) {
            if (actorStates.incapacitated(owner)) endCurrentTurn(encounter, UUID.randomUUID(), state.version());
            return;
        }
        var timing = TriggeredAbilityInvocation.Timing.OWNER_TURN_START;
        var id = new EncounterAuthority.TurnBoundary(encounter, state.round(), owner).operation();
        var snapshot = host.operationSnapshot(id, null, encounter, owner, owner, null, host.clock(),
                state.version(), cc.sighs.dndturn.platform.spatial.MinecraftCoordinates.cell(actor.blockPosition()), null, OperationRecord.Kind.TURN_START);
        if (!engine.beginOperation(snapshot)) return;
        outcomes.enterOutcome();
        try {
            int cursor = engine.resultCursor(encounter);
            triggers.drain(actorStates.context(actor), snapshot, timing);
            var children = engine.childOutcome(snapshot, cursor, OperationRecord.Outcome.COMPLETED);
            engine.publish(encounter, id, 0, children.outcome(), "turn start settled", 0, children.damage(), true);
        } catch (RuntimeException failure) {
            if (engine.pendingOperation(encounter, id) != null)
                engine.publish(encounter, id, 0, OperationRecord.Outcome.UNKNOWN, "turn start interrupted", 0, 0, true);
            throw failure;
        } finally {
            outcomes.exitOutcome();
            if (outcomes.outcomeDepth() == 0) outcomes.flushWorldOutcome();
            if (engine.encounterIds().contains(encounter)) host.sync(engine.stateView(encounter));
        }
    }

    public void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent) {
        requireThread();
        var operation = engine.pendingOperation(encounter, parent);
        if (operation != null) triggers.drain(actor, operation,
                TriggeredAbilityInvocation.Timing.IMMEDIATE);
    }
    /** Scoped pre-write boundary; the damage driver retains ownership of the original hurt call. */
    public boolean cancelDamageAttempt(LivingEntity target, net.minecraft.world.damagesource.DamageSource source,
                                       float amount, UUID operationId) {
        requireThread();
        UUID encounter = engine.encounterOf(target.getUUID());
        if (encounter == null || operationId == null) return false;
        var operation = engine.pendingOperation(encounter, operationId);
        if (operation == null || !target.getUUID().equals(operation.target())) return false;
        UUID eventId = UUID.nameUUIDFromBytes(("damage-attempt:" + operationId + ":" + target.getUUID())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var event = new CausalEvent(eventId, operationId,
                engine.operationRoot(encounter, operationId), encounter, engine.stateView(encounter).version(),
                operation.owner(), target.getUUID(), CausalEvent.Phase.ATTEMPT,
                new CausalEvent.Damage(amount,
                        source.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE),
                        source.getDirectEntity() == null ? null : source.getDirectEntity().getUUID()));
        var actor = actorStates.context(target);
        actorStates.damageAttempt(actor, event);
        var decision = triggers.drainAttempt(actor, operation, event);
        actor.verifyCurrent();
        if (!operation.equals(engine.pendingOperation(encounter, operationId)))
            throw new IllegalStateException("damage operation invalidated by reaction");
        return decision.disposition() == Intervention.Disposition.CANCEL;
    }
    public Entity damageBody(LivingEntity actor, UUID operationId) {
        requireThread();
        var encounter = engine.encounterOf(actor.getUUID());
        if (encounter == null || operationId == null) return actor;
        var operation = engine.pendingOperation(encounter, operationId);
        if (operation == null || !actor.getUUID().equals(operation.target())) return actor;
        var intent = engine.operationIntent(encounter, operationId);
        if (intent == null || intent.target().facet() == null) return actor;
        if (!actor.getUUID().equals(intent.target().entity())) throw new IllegalStateException("facet actor differs from damage target");
        var hit = BodyTargets.resolve(actor, intent.target().facet());
        if (DamageReceivers.server().find(hit) == null) throw new IllegalStateException("facet receiver unsupported");
        return hit.body();
    }


    public static boolean inMeleeReach(LivingEntity actor, LivingEntity target) {
        BlockPos from = actor.blockPosition();
        BlockPos to = target.blockPosition();
        return from.distManhattan(to) <= 3
            && new GridCell(from.getX(), from.getY(), from.getZ()).chebyshev(
                new GridCell(to.getX(), to.getY(), to.getZ())) <= CombatRules.MELEE_RANGE
            && actor.hasLineOfSight(target);
    }

    public OperationRecord.Result endTurn(UUID encounterId, ServerPlayer actor,
                                          UUID operationId, long expectedVersion) {
        requireThread();
        return endTurnAs(encounterId, actor.getUUID(), actor, operationId, expectedVersion);
    }

    /** Prototype DASH spends one action and grants one captured movement budget immediately. */
    public OperationRecord.Result dash(ServerPlayer actor, UUID operationId,
                                                   long expectedVersion) {
        requireThread();
        Objects.requireNonNull(operationId);
        UUID encounterId = engine.encounterOf(actor.getUUID());
        if (encounterId == null)
            throw new IllegalStateException("DASH requires active membership");
        OperationRecord.Result previous = engine.resultFor(encounterId, operationId);
        if (previous != null) {
            if (previous.snapshot().kind() != OperationRecord.Kind.DASH
                || !previous.snapshot().owner().equals(actor.getUUID())
                || previous.snapshot().encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        StateView state = engine.stateView(encounterId);
        if (state.version() != expectedVersion || (state.phase() != EncounterPhase.ACTIVE && state.phase() != EncounterPhase.CANDIDATE)
            || !actor.getUUID().equals(state.current()) || MovementExecutionCoordinator.unsupportedPlayerMovement(actor)
            || movement.hasPlayerMoveLease(actor.getUUID())
            || !state.region().dimension().equals(actor.level().dimension().identifier().toString())
            || !state.region().containsPoint(pointOf(actor).x(), pointOf(actor).y(), pointOf(actor).z()))
            throw new IllegalStateException("DASH is not authorized in this phase or position");
        Math.addExact(expectedVersion, 2);
        BlockPos pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = host.operationSnapshot(operationId, null,
            encounterId, actor.getUUID(), actor.getUUID(), null, host.clock(),
            expectedVersion, new GridCell(pos.getX(), pos.getY(), pos.getZ()), null,
            OperationRecord.Kind.DASH);
        if (!engine.beginOperation(snapshot)) throw new IllegalStateException("DASH action is unavailable");
        OperationRecord.Result result = engine.publish(encounterId, operationId, 0,
            OperationRecord.Outcome.COMPLETED,
            "DASH granted " + engine.roundTime(encounterId).ticks() + " movement ticks", 0, 0, true);
        host.sync(engine.stateView(encounterId));
        return result;
    }

    /** Prototype defensive host.executions() use the same server-owned action budget as ATTACK and DASH. */
    public OperationRecord.Result defensiveAction(ServerPlayer actor, UUID operationId,
                                                               long expectedVersion,
                                                               OperationRecord.Kind kind) {
        requireThread();
        Objects.requireNonNull(operationId);
        if (kind != OperationRecord.Kind.DODGE && kind != OperationRecord.Kind.DISENGAGE)
            throw new IllegalArgumentException("unsupported defensive action");
        UUID encounterId = engine.encounterOf(actor.getUUID());
        if (encounterId == null)
            throw new IllegalStateException(kind + " requires active membership");
        OperationRecord.Result previous = engine.resultFor(encounterId, operationId);
        if (previous != null) {
            if (previous.snapshot().kind() != kind
                || !previous.snapshot().owner().equals(actor.getUUID())
                || previous.snapshot().target() != null
                || previous.snapshot().encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        StateView state = engine.stateView(encounterId);
        if (state.version() != expectedVersion || state.phase() != EncounterPhase.ACTIVE
            || !actor.getUUID().equals(state.current()) || movement.hasPlayerMoveLease(actor.getUUID())
            || !state.region().dimension().equals(actor.level().dimension().identifier().toString())
            || !state.region().containsPoint(pointOf(actor).x(), pointOf(actor).y(), pointOf(actor).z()))
            throw new IllegalStateException(kind + " is not authorized in this phase or position");
        Math.addExact(expectedVersion, 2);
        BlockPos pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = host.operationSnapshot(operationId, null,
            encounterId, actor.getUUID(), actor.getUUID(), null, host.clock(),
            expectedVersion, new GridCell(pos.getX(), pos.getY(), pos.getZ()), null, kind);
        if (!engine.beginOperation(snapshot)) throw new IllegalStateException(kind + " action is unavailable");
        OperationRecord.Result result = engine.publish(encounterId, operationId, 0,
            OperationRecord.Outcome.COMPLETED,
            kind == OperationRecord.Kind.DODGE ? "dodge until next own turn"
                : "disengage until end of this turn", 0, 0, true);
        host.sync(engine.stateView(encounterId));
        return result;
    }

    /** Explicit administrator capability: end the current member's turn, including a Mob turn. */
    public OperationRecord.Result endCurrentTurn(UUID encounterId,
                                                                UUID operationId, long expectedVersion) {
        requireThread();
        OperationRecord.Result previous = engine.resultFor(encounterId, operationId);
        if (previous != null) return matchingEndTurn(previous, previous.snapshot().owner(), expectedVersion);
        StateView state = engine.stateView(encounterId);
        if (state.current() == null) throw new IllegalStateException("no current member in " + state.phase());
        Entity actor = null;
        for (ServerLevel level : server.getAllLevels()) {
            actor = level.getEntity(state.current());
            if (actor != null) break;
        }
        if (actor == null) throw new IllegalStateException("current member is not loaded");
        return endTurnAs(encounterId, state.current(), actor, operationId, expectedVersion);
    }

    private OperationRecord.Result endTurnAs(UUID encounterId, UUID owner, Entity actor,
                                             UUID operationId, long expectedVersion) {
        Objects.requireNonNull(operationId);
        OperationRecord.Result previous = engine.resultFor(encounterId, operationId);
        if (previous != null) return matchingEndTurn(previous, owner, expectedVersion);
        StateView state = engine.stateView(encounterId);
        if (state.version() != expectedVersion) throw ActionFailure.staleEncounter();
        if (!actor.level().tickRateManager().runsNormally()) throw new IllegalStateException("global freeze holds turn settlement");
        if (host.executions() != null && host.executions().running(owner))
            throw new IllegalStateException("cancel the active plan before ending the turn");
        if (host.executions() != null && host.executions().controlFault(owner))
            throw new IllegalStateException("control release requires reconciliation before ending the turn");
        var pos = actor.blockPosition();
        OperationRecord.Snapshot snapshot = host.operationSnapshot(operationId, null,
            encounterId, owner, owner, null, host.clock(),
            state.version(), new GridCell(pos.getX(), pos.getY(), pos.getZ()), null,
            OperationRecord.Kind.END_TURN);
        if (!engine.beginOperation(snapshot)) throw new IllegalStateException("end turn not authorized");
        outcomes.enterOutcome();
        try {
        if(actor instanceof LivingEntity living) vanillaEffects.settle(living,snapshot);
        if (state.phase() == EncounterPhase.CANDIDATE) {
            // A candidate turn boundary reviews every directed Mob target, including player turns.
            for (UUID sourceId : state.members().keySet()) {
                Entity found = host.resolve(sourceId);
                if (!(found instanceof Mob mob)) continue;
                LivingEntity target = mob.getTarget();
                for (UUID memberId : state.members().keySet()) {
                    if (!memberId.equals(sourceId)) engine.setHostile(encounterId, sourceId, memberId,
                        target != null && target.getUUID().equals(memberId));
                }
            }
        }
        actorStates.advance(owner, EffectDefinition.Clock.TURN_END, operationId);
        if (actor instanceof LivingEntity living && living.isAlive())
            triggers.drain(actorStates.context(living), snapshot,
                    TriggeredAbilityInvocation.Timing.OWNER_TURN_END);
        OperationRecord.Result result = engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.COMPLETED,
            "turn ended", 0, 0, true);
        return result;
        } catch(RuntimeException failure) {
            if(engine.pendingOperation(encounterId,operationId)!=null)
                engine.publish(encounterId,operationId,0,OperationRecord.Outcome.UNKNOWN,
                    "turn settlement uncertain; not replayed: "+failure.getClass().getSimpleName(),0,0,true);
            // Unknown native effects cannot be made safe by trying the boundary again.
            outcomes.stop(encounterId);
            throw failure;
        } finally {
            outcomes.exitOutcome();
            if(outcomes.outcomeDepth()==0) {
                outcomes.flushWorldOutcome();
            }
            if(engine.encounterIds().contains(encounterId)) host.sync(engine.stateView(encounterId));
        }
    }

    private static OperationRecord.Result matchingEndTurn(OperationRecord.Result previous, UUID owner,
                                                           long expectedVersion) {
        if (previous.snapshot().kind() != OperationRecord.Kind.END_TURN
            || !previous.snapshot().owner().equals(owner)
            || previous.snapshot().encounterVersion() != expectedVersion)
            throw new IllegalStateException("operation ID payload conflict");
        return previous;
    }

    public OperationRecord.Result attack(LivingEntity actor, UUID targetId,
                                                                  UUID operationId, long expectedVersion) {
        return attack(actor, targetId, operationId, expectedVersion, null, false);
    }
    public OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                     java.util.function.Consumer<OperationRecord.Result> complete) {
        context.verifyCurrent();
        LivingEntity actor = context.body();
        outcomes.enterOutcome();
        try {
            var result = attack(actor, target, operation, engine.stateView(engine.encounterOf(actor.getUUID())).version(), parent, false);
            // The confirmed synchronous attack is the final step of this melee plan.
            complete.accept(result);
            return result;
        } finally {
            outcomes.exitOutcome();
            if (outcomes.outcomeDepth() == 0) {
                outcomes.flushWorldOutcome();
            }
        }
    }

    OperationRecord.Result periodicPoison(LiveActorContext victim, UUID parent) {
        var cause = engine.pendingOperation(engine.encounterOf(victim.id()), parent);
        if (cause == null || cause.kind() != OperationRecord.Kind.TRIGGERED || !cause.owner().equals(victim.id())
                || !cause.intent().behaviorId().equals("dndturn:arrow_condition_tick"))
            throw new IllegalStateException("missing poison interval");
        return damagePlan(victim, victim.id(), UUID.randomUUID(), parent, ArrowConditions.POISON_DAMAGE, false);
    }

    public OperationRecord.Result damagePlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                             MobAction action, boolean advantage) {
        requireThread();
        context.verifyCurrent();
        var actor = context.body();
        var level = context.level();
        UUID encounter = engine.encounterOf(context.id());
        if (encounter == null || !(level.getEntity(target) instanceof LivingEntity living) || !living.isAlive()
                || (actor == living || actor instanceof ServerPlayer) && action != ArrowConditions.POISON_DAMAGE
                || DamageReceivers.server().find(living) == null)
            throw new IllegalStateException("damage source or target unavailable");
        var cause = engine.pendingOperation(encounter, parent);
        StateView state = engine.stateView(encounter);
        if (cause == null || !cause.owner().equals(context.id()) || !state.members().containsKey(target)
                || state.phase() != EncounterPhase.ACTIVE || action.damage().isEmpty() && action.saveAbility() == null)
            throw new IllegalStateException("missing damage cause or target");
        var source = level.damageSources().source(TacticalDamageContext.DAMAGE_TYPE, actor);
        var defense = actorStates.snapshots().defense(living);
        var targetDefinition = EncounterContentCache.server().mob(encounter, living);
        int ac = armorClass(living, defense);
        int reduction = RuleResolver.reduction(defense);
        boolean attack = action.kind() == MobAction.Kind.ATTACK;
        var mode = CombatRules.mode(attack && advantage, attack && (state.members().get(target).dodging()
                || action.longRange() > 0 && actor.distanceTo(living) > action.range()));
        UUID permit = UUID.randomUUID();
        engine.issueOutcomePermit(new EncounterAuthority.OutcomePermit(permit, encounter, parent,
                context.id(), Set.of(target), Set.of(EncounterPhase.ACTIVE), 1, state.round()));
        try {
            var snapshot = host.operationSnapshot(operation, parent, encounter, context.id(), context.id(),
                    target, host.clock(), engine.stateView(encounter).version(),
                    new GridCell(actor.getBlockX(), actor.getBlockY(), actor.getBlockZ()),
                    new GridCell(living.getBlockX(), living.getBlockY(), living.getBlockZ()), OperationRecord.Kind.DAMAGE);
            if (!engine.beginOperation(snapshot, permit)) throw new IllegalStateException("damage permit rejected");
        } finally {
            engine.revokeEffectPermit(encounter, permit);
        }
        outcomes.enterOutcome();
        try {
            var random = damageResolution.random(encounter);
            var roll = attack ? CombatRules.rollAttack(random, mode, ac, action.attackBonus())
                    : new CombatRules.AttackRoll(0, 0, 0, 0, true, false);
            DamagePacket.Save save = null;
            if (roll.hit() && action.saveAbility() != null) {
                var check = SaveService.roll(living, action.saveAbility(), action.saveDc(), action.id(), random);
                save = new DamagePacket.Save(check.die(), check.bonus(), check.dc(), check.success());
            }
            var parts = roll.hit() && !action.damage().isEmpty() ? new DamagePacket(action.damage()).resolve(
                    DefenseProfile.from(targetDefinition, action.magical()), random, save,
                    action.saveFrom(), action.halfOnSave()) : List.<DamagePacket.Resolved>of();
            int base = parts.stream().mapToInt(DamagePacket.Resolved::applied).sum();
            int amount = CombatRules.damageAfterReduction(base, reduction, roll.critical());
            context.verifyCurrent();
            if (level.getEntity(target) != living || !living.isAlive() || !encounter.equals(engine.encounterOf(target)))
                throw new IllegalStateException("damage target changed during resolution");
            var equipment = equipmentSnapshot(actor, living);
            float before = living.getHealth(), absorption = living.getAbsorptionAmount();
            var attacker = EncounterContentCache.server().mob(encounter, actor);
            boolean venom = attacker != null && attacker.passives().contains(
                    cc.sighs.dndturn.domain.mob.MobDefinition.Trait.STABILIZING_VENOM);
            var observed = amount == 0 ? null
                    : TacticalDamageContext.hurtObserved(level, living, source, amount, false, operation, this,
                            new SurvivalRules(encounter, roll.critical(), reduction, parts, venom, random));
            float loss = Math.max(0, before - living.getHealth());
            float absorbed = Math.max(0, absorption - living.getAbsorptionAmount());
            boolean accepted = observed != null && observed.accepted();
            var stage = !roll.hit() ? DamageTrace.Stage.MISS : amount == 0 ? DamageTrace.Stage.ZERO_DAMAGE
                    : accepted ? DamageTrace.Stage.VANILLA_ACCEPTED : DamageTrace.Stage.VANILLA_REJECTED;
            var evidence = DamageResolution.damageEvidence(actor, state, stage, observed,
                    equipmentChanges(equipment, equipmentSnapshot(actor, living)), null, false).withSegments(parts, save);
            var trace = attackTrace(operation, target, mode, roll, ac, base, reduction, amount, accepted, absorbed, loss, evidence);
            var outcome = amount == 0 || accepted ? OperationRecord.Outcome.COMPLETED
                    : loss + absorbed > 0 ? OperationRecord.Outcome.PARTIAL : OperationRecord.Outcome.REJECTED;
            var result = engine.publish(encounter, operation, 0, outcome, action.id() + " " + stage, 0, loss, true, trace);
            if (observed != null) actorStates.observedHit(operation, actor, living, accepted, loss + absorbed);
            return result;
        } catch (RuntimeException failure) {
            LOGGER.error("Damage operation {} requires reconciliation", operation, failure);
            if (engine.resultFor(encounter, operation) != null) throw failure;
            return engine.publish(encounter, operation, 0, OperationRecord.Outcome.UNKNOWN,
                    "damage outcome unknown", 0, 0, true);
        } finally {
            outcomes.exitOutcome();
            if (outcomes.outcomeDepth() == 0) outcomes.flushWorldOutcome();
        }
    }

    private OperationRecord.Result attack(LivingEntity actor, UUID targetId,
                                          UUID operationId, long expectedVersion, UUID planParent, boolean intrusion) {
        requireThread();
        Objects.requireNonNull(targetId);
        Objects.requireNonNull(operationId);
        UUID encounterId = engine.encounterOf(actor.getUUID());
        if (encounterId == null) throw new IllegalStateException("attacker is not a member");
        OperationRecord.Result previous = engine.resultFor(encounterId, operationId);
        if (previous != null) {
            OperationRecord.Snapshot snapshot = previous.snapshot();
            if (snapshot.kind() != OperationRecord.Kind.ATTACK || !snapshot.owner().equals(actor.getUUID())
                || !targetId.equals(snapshot.target()) || snapshot.encounterVersion() != expectedVersion)
                throw new IllegalStateException("operation ID payload conflict");
            return previous;
        }
        StateView state = engine.stateView(encounterId);
        if (state.version() != expectedVersion) throw ActionFailure.staleEncounter();
        if (state.phase() != EncounterPhase.CANDIDATE && state.phase() != EncounterPhase.ACTIVE)
            throw new IllegalStateException("not a member attack phase");
        if (!state.members().containsKey(targetId) || !intrusion && !actor.getUUID().equals(state.current()))
            throw new IllegalStateException("attacker or target not authorized");
        if (!(actor.level() instanceof ServerLevel level) || actor.isDeadOrDying())
            throw new IllegalStateException("attacker is not a loaded living member");
        Entity found = level.getEntity(targetId);
        if (!(found instanceof LivingEntity target) || target.isDeadOrDying())
            throw new IllegalStateException("target is not a loaded living member");
        if (MeleeAdapters.server().attacker(actor) == null)
            throw new IllegalStateException("attacker melee adapter unavailable");
        var receiver = DamageReceivers.server().find(target);
        if (receiver == null) throw new IllegalStateException("target combat adapter unavailable");
        // Mob-to-Mob requires Encounter hostility; player attacks still cannot become PvP.
        if (actor == target || actor instanceof ServerPlayer && target instanceof ServerPlayer
            || !(actor instanceof ServerPlayer) && !(target instanceof ServerPlayer)
                && !engine.isHostile(encounterId, actor.getUUID(), targetId)
                && !engine.isHostile(encounterId, targetId, actor.getUUID()))
            throw new IllegalStateException("melee relationship unsupported");
        Vec3 actorCenter = actor.getBoundingBox().getCenter();
        Vec3 targetCenter = target.getBoundingBox().getCenter();
        if (!state.region().dimension().equals(level.dimension().identifier().toString())
            || !inMeleeReach(actor, target)) throw new IllegalStateException("target is outside supported melee reach");
        boolean openingAdvantage = actor instanceof ServerPlayer
            && !engine.hasAttemptedAttack(encounterId, actor.getUUID())
            && receiver.unawareOf(target, actor);
        var plan = planParent == null ? null : engine.pendingOperation(encounterId, planParent);
        // Native mob profiles replace both the global bonus and the native attack attribute input.
        // Created players use the migrated classes weapon dice/properties instead of vanilla attack damage.
        AttackProfile profile;
        if (actor instanceof ServerPlayer player) {
            profile = cc.sighs.dndturn.platform.server.character.PlayerWeaponRules.profile(player,
                actorStates.state(player.getUUID()).persistent().character());
        } else {
            profile = EncounterContentCache.server().attackProfile(encounterId, actor.getUUID());
        }
        double directMeleeDamage = plan != null || profile != null ? 0 : actor instanceof ServerPlayer
            ? actor.getMainHandItem().getOrDefault(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY)
                .compute(Attributes.ATTACK_DAMAGE, 0.0, EquipmentSlot.MAINHAND)
            : MeleeAdapters.server().attacker(actor).intrinsicDamage().applyAsDouble(actor);
        var effects = plan == null ? new AbilityExecutor.MeleeEffects(Math.max(0, directMeleeDamage),
            host.knockback(encounterId), false, actor instanceof ServerPlayer)
            : AbilityExecutors.resolve(plan.intent()).meleeEffects(actorStates.context(actor), host.knockback(encounterId));
        double weaponAttribute = effects.baseDamage();
        var defenseFacts = actorStates.snapshots().defense(target);
        double toughness = defenseFacts.read(RuleFacts.DEFENSE, RuleFacts.TOUGHNESS);
        if (!Double.isFinite(weaponAttribute) || !Double.isFinite(toughness)
            || weaponAttribute > Integer.MAX_VALUE || toughness > Integer.MAX_VALUE)
            throw new IllegalStateException("unsupported weapon or toughness attribute");
        double weaponDamage = Math.max(0, weaponAttribute);
        int reduction = RuleResolver.reduction(defenseFacts);
        AttackResolution.validateDamage(weaponDamage,
                AttackResolution.defense(defenseFacts));
        int ac = armorClass(target, defenseFacts);
        var origin = actor.blockPosition();
        var destination = target.blockPosition();
        OperationRecord.Snapshot root = host.operationSnapshot(operationId, planParent,
            encounterId, actor.getUUID(), actor.getUUID(), targetId, host.clock(), expectedVersion,
            new GridCell(origin.getX(), origin.getY(), origin.getZ()),
            new GridCell(destination.getX(), destination.getY(), destination.getZ()), OperationRecord.Kind.ATTACK);
        if (!(intrusion ? engine.beginIntrusionAttack(root) : planParent == null ? engine.beginOperation(root) : engine.beginPlanStep(root))) throw new IllegalStateException("attack already executing or unauthorized");
        UUID permitId = null;
        UUID damageId = null;
        boolean effectStarted = false;
        try {
        // Candidate activation can deliver an actor turn boundary. Rebind facts after that rule mutation.
        defenseFacts = actorStates.snapshots().defense(target);
        reduction = RuleResolver.reduction(defenseFacts);
        ac = armorClass(target, defenseFacts);
        AttackResolution.validateDamage(weaponDamage,
                new AttackResolution.Defense(ac, reduction));
        if (plan != null && actorStates.snapshots().capture(actorStates.context(actor), AbilityAdapterRegistry.definitions().require(plan.intent()))
                .abilities().stream().noneMatch(binding -> binding.id().equals(plan.intent().behaviorId())
                    && binding.source().equals(plan.intent().source()))) throw ActionFailure.source("grant changed at attack admission");
        // Admission above is the once-only operation boundary, including misses and zero damage.
        DebugDiagnostics.log("ATTACK_ACCEPTED", () -> "op=" + operationId + " parent=" + planParent
            + " encounter=" + encounterId + " actor=" + actor.getUUID() + " target=" + targetId);
        host.swing(actor, encounterId, operationId, net.minecraft.world.InteractionHand.MAIN_HAND);
        CombatRules.RollMode rollMode = CombatRules.mode(openingAdvantage,
            state.members().get(targetId).dodging());
        var resolved = damageResolution.resolveAttack(encounterId, target, ac, reduction, weaponDamage, rollMode, null,
            profile == null ? CombatRules.ATTACK_BONUS : profile.attackBonus(), profile);
        var damagePlan = resolved.plan();
        double baseDamage = damagePlan.input().baseDamage();
        CombatRules.AttackRoll roll = damagePlan.roll();
        if (!roll.hit()) {
            DamageTrace trace = attackTrace(operationId, targetId, rollMode, roll, ac,
                baseDamage, reduction, 0, false, 0, 0,
                resolved.evidence(damageEvidence(actor, state, DamageTrace.Stage.MISS, null, List.of())));
            OperationRecord.Result result = engine.publish(encounterId, operationId, 0,
                OperationRecord.Outcome.COMPLETED, "miss: die=" + roll.die() + " AC=" + ac, 0, 0, true, trace);
            host.sync(engine.stateView(encounterId));
            return result;
        }
        int tacticalDamage = damagePlan.damage();
        if (tacticalDamage == 0 && !effects.observeZeroDamage()) {
            DamageTrace trace = attackTrace(operationId, targetId, rollMode, roll, ac,
                baseDamage, reduction, 0, false, 0, 0,
                resolved.evidence(damageEvidence(actor, state, DamageTrace.Stage.ZERO_DAMAGE, null, List.of())));
            OperationRecord.Result result = engine.publish(encounterId, operationId, 0,
                OperationRecord.Outcome.COMPLETED, "hit with zero tactical damage", 0, 0, true, trace);
            host.sync(engine.stateView(encounterId));
            return result;
        }
        permitId = UUID.randomUUID();
        engine.issueOutcomePermit(new EncounterAuthority.OutcomePermit(permitId, encounterId, operationId,
            actor.getUUID(), Set.of(targetId), Set.of(EncounterPhase.ACTIVE), 1,
            engine.stateView(encounterId).round()));
        damageId = UUID.randomUUID();
        OperationRecord.Snapshot child = host.operationSnapshot(damageId, operationId,
            encounterId, actor.getUUID(), actor.getUUID(), targetId, host.clock(),
            engine.stateView(encounterId).version(), root.sourceCell(), root.targetCell(),
            OperationRecord.Kind.DAMAGE);
        if (!engine.beginOperation(child, permitId)) throw new IllegalStateException("damage permit rejected");
        DamageSource source = level.damageSources().source(TacticalDamageContext.DAMAGE_TYPE, actor);
        float healthBefore = target.getHealth();
        float absorptionBefore = target.getAbsorptionAmount();
        Map<EquipmentKey, EquipmentValue> equipmentBefore = equipmentSnapshot(actor, target);
        effectStarted = true;
        outcomes.enterOutcome();
        try {
            var observed = TacticalDamageContext.hurtObserved(level, target, source, tacticalDamage,
                effects.knockback(), damageId, this,
                    new SurvivalRules(encounterId, roll.critical(), reduction, resolved.segments(), false, damageResolution.random(encounterId)));
            boolean accepted = observed.accepted();
            if (accepted && roll.critical()) level.getChunkSource().sendToTrackingPlayersAndSelf(target,
                new net.minecraft.network.protocol.game.ClientboundAnimatePacket(target,
                    net.minecraft.network.protocol.game.ClientboundAnimatePacket.CRITICAL_HIT));
            if (accepted && effects.heldItemHooks() && actor instanceof ServerPlayer player) {
                ItemStack weapon = player.getMainHandItem();
                if (weapon.hurtEnemy(target, player)) weapon.postHurtEnemy(target, player);
            }
            float healthLoss = Math.max(0, healthBefore - target.getHealth());
            float absorptionLoss = Math.max(0, absorptionBefore - target.getAbsorptionAmount());
            OperationRecord.Outcome effectOutcome = accepted ? OperationRecord.Outcome.COMPLETED
                : healthLoss > 0 || absorptionLoss > 0 ? OperationRecord.Outcome.PARTIAL
                : OperationRecord.Outcome.REJECTED;
            DamageTrace trace = attackTrace(operationId, targetId, rollMode, roll, ac,
                baseDamage, reduction, tacticalDamage, accepted, absorptionLoss, healthLoss,
                resolved.evidence(damageEvidence(actor, state, accepted ? DamageTrace.Stage.VANILLA_ACCEPTED
                    : DamageTrace.Stage.VANILLA_REJECTED, observed,
                    equipmentChanges(equipmentBefore, equipmentSnapshot(actor, target)))));
            engine.publish(encounterId, damageId, 0, effectOutcome,
                "vanilla hurtServer=" + accepted + " absorptionLoss=" + absorptionLoss
                    + " healthLoss=" + healthLoss, 0, healthLoss, true);
            actorStates.observedHit(damageId, actor, target, accepted, healthLoss + absorptionLoss);
            return engine.publish(encounterId, operationId, 0, effectOutcome == OperationRecord.Outcome.PARTIAL
                    ? effectOutcome : OperationRecord.Outcome.COMPLETED,
                "attack hit: die=" + roll.die() + " effect=" + effectOutcome, 0, healthLoss, true, trace);
        } catch (RuntimeException error) {
            if (engine.resultFor(encounterId, damageId) == null)
                engine.publish(encounterId, damageId, 0, OperationRecord.Outcome.UNKNOWN,
                    "world damage outcome unknown: " + error.getClass().getSimpleName(), 0, 0, true);
            LOGGER.error("Tactical damage {} requires reconciliation", damageId, error);
            if (engine.resultFor(encounterId, operationId) == null)
                return engine.publish(encounterId, operationId, 0, OperationRecord.Outcome.UNKNOWN,
                    "world damage outcome unknown", 0, 0, true);
            return engine.resultFor(encounterId, operationId);
        } finally {
            outcomes.exitOutcome();
            outcomes.flushWorldOutcome();
            if (engine.encounterIds().contains(encounterId)) host.sync(engine.stateView(encounterId));
        }
        } catch (RuntimeException error) {
            OperationRecord.Result known = engine.resultFor(encounterId, operationId);
            if (known != null) return known;
            if (!engine.encounterIds().contains(encounterId)) throw error;
            OperationRecord.Outcome outcome = effectStarted
                ? OperationRecord.Outcome.UNKNOWN : OperationRecord.Outcome.REJECTED;
            if (damageId != null && engine.pendingOperation(encounterId, damageId) != null)
                engine.publish(encounterId, damageId, 0, outcome,
                    effectStarted ? "damage effect outcome unknown" : "damage preparation failed", 0, 0, true);
            if (permitId != null && !effectStarted) engine.revokeEffectPermit(encounterId, permitId);
            if (engine.pendingOperation(encounterId, operationId) != null) {
                OperationRecord.Result failed = engine.publish(encounterId, operationId, 0, outcome,
                    (effectStarted ? "attack effect outcome unknown: " : "attack preparation failed: ")
                        + error.getClass().getSimpleName(), 0, 0, true);
                host.sync(engine.stateView(encounterId));
                return failed;
            }
            throw error;
        }
    }

    private int armorClass(LivingEntity target, cc.sighs.dndturn.domain.fact.FactSlice defenseFacts) {
        int player = PlayerArmorRules.armorClass(target,
            actorStates.state(target.getUUID()).persistent().character());
        return player >= 0 ? player : RuleResolver.armorClass(defenseFacts);
    }

    public DamageTrace rangedTrace(LivingEntity player, UUID targetId, UUID operation, boolean opening) {
        var state = engine.stateView(engine.encounterOf(player.getUUID()));
        LivingEntity target = (LivingEntity) player.level().getEntity(targetId);
        var defenseFacts = actorStates.snapshots().defense(target);
        int ac = armorClass(target, defenseFacts);
        var binding = EncounterContentCache.server().participant(state.id(), player.getUUID());
        var ranged = binding == null ? null : binding.rangedAction();
        var mode = CombatRules.mode(opening, state.members().get(targetId).dodging()
                || ranged != null && ranged.longRange() > 0 && player.distanceTo(target) > ranged.range());
        int reduction = RuleResolver.reduction(defenseFacts);
        // The launch intent captures the roll; actual projectile base damage is captured at insertion.
        AttackProfile profile;
        if (player instanceof ServerPlayer shooter) {
            profile = cc.sighs.dndturn.platform.server.character.PlayerWeaponRules.profile(shooter,
                actorStates.state(shooter.getUUID()).persistent().character());
        } else {
            profile = binding == null ? null : binding.rangedProfile();
        }
        double base = 0;
        var plan = damageResolution.resolveAttack(state.id(), target, ac, reduction, base, mode, null,
            profile == null ? CombatRules.ATTACK_BONUS : profile.attackBonus(), null).plan();
        var roll = plan.roll();
        return attackTrace(operation, targetId, mode, roll, ac, base, reduction,
            plan.damage(), false, 0, 0, null);
    }
    private void requireThread() { if (!server.isSameThread()) throw new IllegalStateException("combat action requires server thread"); }
    private static EncounterRegion.Point pointOf(Entity entity) { Vec3 c = entity.getBoundingBox().getCenter(); return new EncounterRegion.Point(c.x, c.y, c.z); }

    public OperationRecord.Result intrusionAttack(LiveActorContext context, UUID target, UUID operation,
                                           java.util.function.Consumer<OperationRecord.Result> complete) {
        context.verifyCurrent();
        LivingEntity actor = context.body();
        outcomes.enterOutcome();
        try {
            var result = attack(actor, target, operation,
                engine.stateView(engine.encounterOf(actor.getUUID())).version(), null, true);
            complete.accept(result);
            return result;
        } finally {
            outcomes.exitOutcome();
            if (outcomes.outcomeDepth() == 0) outcomes.flushWorldOutcome();
        }
    }
    /** The caller has canceled native damage; resolve before leaving that damage boundary. */
    public boolean interceptMeleeIntrusion(LivingEntity target, DamageSource source) {
        requireThread();
        if (!(source.getEntity() instanceof LivingEntity attacker) || source.getDirectEntity() != attacker
            || attacker == target || attacker.isDeadOrDying() || target.isDeadOrDying()
            || attacker.level() != target.level() || host.resolve(attacker.getUUID()) != attacker
            || host.resolve(target.getUUID()) != target
            || attacker instanceof ServerPlayer && target instanceof ServerPlayer) return false;
        UUID encounterId = engine.encounterOf(target.getUUID());
        if (encounterId == null || engine.encounterOf(attacker.getUUID()) != null) return false;
        StateView state = engine.stateView(encounterId);
        if ((state.phase() != EncounterPhase.CANDIDATE && state.phase() != EncounterPhase.ACTIVE)
            || engine.hasPendingOperations(encounterId)) return false;
        if (!inMeleeReach(attacker, target) || MeleeAdapters.server().attacker(attacker) == null
            || DamageReceivers.server().find(target) == null) return false;
        if (!host.admitIntruder(attacker.getUUID(), target.getUUID())) return false;
        UUID operation = UUID.randomUUID();
        intrusionAttack(actorStates.context(attacker), target.getUUID(), operation, result -> {});
        return true;
    }
}
