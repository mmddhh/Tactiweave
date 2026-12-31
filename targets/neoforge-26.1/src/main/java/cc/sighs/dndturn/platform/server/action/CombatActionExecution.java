package cc.sighs.dndturn.platform.server.action;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.platform.server.movement.MovementExecutionCoordinator;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController;
import com.mojang.logging.LogUtils;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** Executes attacks and explicit turn actions through the shared rule authority and observed world effects. */
public final class CombatActionExecution implements cc.sighs.dndturn.platform.server.damage.DamageAttempt {
    final TurnCommands turnCommands = new TurnCommands(this);
    private final TurnTriggers turnTriggers = new TurnTriggers(this);
    final AttackExecution attackExecution = new AttackExecution(this);
    final DamageExecution damageExecution = new DamageExecution(this);
    private final IntrusionAttacks intrusionAttacks = new IntrusionAttacks(this);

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
    static final Logger LOGGER = LogUtils.getLogger();
    final MinecraftServer server;
    final EncounterAuthority engine;
    final ActorStateAuthority actorStates;
    final MovementExecutionCoordinator movement;
    final VanillaEffectRoundController vanillaEffects;
    final DamageResolution damageResolution;
    final TriggeredAbilities triggers;
    final Outcomes outcomes;
    final Host host;

    public CombatActionExecution(MinecraftServer server, EncounterAuthority engine, ActorStateAuthority actorStates,
            MovementExecutionCoordinator movement, VanillaEffectRoundController vanillaEffects, DamageResolution damageResolution,
            TriggeredAbilities triggers, Outcomes outcomes, Host host) {
        this.server = server; this.engine = engine; this.actorStates = actorStates; this.movement = movement;
        this.vanillaEffects = vanillaEffects; this.damageResolution = damageResolution; this.triggers = triggers;
        this.outcomes = outcomes; this.host = host;
    }

    /** Run due reactions after the preceding operation closes and before the next AI submission. */
    public void settleTurnStart(UUID encounter) {
        turnTriggers.settleTurnStart(encounter);
    }

    public void drainImmediateTriggers(LiveActorContext actor, UUID encounter, UUID parent) {
        turnTriggers.drainImmediateTriggers(actor, encounter, parent);
    }

    /** Scoped pre-write boundary; the damage driver retains ownership of the original hurt call. */
    public boolean cancelDamageAttempt(LivingEntity target, net.minecraft.world.damagesource.DamageSource source,
                                       float amount, UUID operationId) {
        return damageExecution.cancelDamageAttempt(target, source, amount, operationId);
    }

    public Entity damageBody(LivingEntity actor, UUID operationId) {
        return damageExecution.damageBody(actor, operationId);
    }

    public static boolean inMeleeReach(LivingEntity actor, LivingEntity target) {
        return AttackExecution.inMeleeReach(actor, target);
    }

    public OperationRecord.Result endTurn(UUID encounterId, ServerPlayer actor,
                                          UUID operationId, long expectedVersion) {
        return turnCommands.endTurn(encounterId, actor, operationId, expectedVersion);
    }

    /** Prototype DASH spends one action and grants one captured movement budget immediately. */
    public OperationRecord.Result dash(ServerPlayer actor, UUID operationId,
                                                   long expectedVersion) {
        return turnCommands.dash(actor, operationId, expectedVersion);
    }

    /** Prototype defensive host.executions() use the same server-owned action budget as ATTACK and DASH. */
    public OperationRecord.Result defensiveAction(ServerPlayer actor, UUID operationId,
                                                               long expectedVersion,
                                                               OperationRecord.Kind kind) {
        return turnCommands.defensiveAction(actor, operationId, expectedVersion, kind);
    }

    /** Explicit administrator capability: end the current member's turn, including a Mob turn. */
    public OperationRecord.Result endCurrentTurn(UUID encounterId,
                                                                UUID operationId, long expectedVersion) {
        return turnCommands.endCurrentTurn(encounterId, operationId, expectedVersion);
    }

    public OperationRecord.Result attack(LivingEntity actor, UUID targetId,
                                                                  UUID operationId, long expectedVersion) {
        return attackExecution.attack(actor, targetId, operationId, expectedVersion);
    }

    public OperationRecord.Result attackPlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                     java.util.function.Consumer<OperationRecord.Result> complete) {
        return attackExecution.attackPlan(context, target, operation, parent, complete);
    }

    OperationRecord.Result periodicPoison(LiveActorContext victim, UUID parent) {
        return turnTriggers.periodicPoison(victim, parent);
    }

    public OperationRecord.Result damagePlan(LiveActorContext context, UUID target, UUID operation, UUID parent,
                                             MobAction action, boolean advantage) {
        return damageExecution.damagePlan(context, target, operation, parent, action, advantage);
    }

    public DamageTrace rangedTrace(LivingEntity player, UUID targetId, UUID operation, boolean opening) {
        return attackExecution.rangedTrace(player, targetId, operation, opening);
    }

    void requireThread() { if (!server.isSameThread()) throw new IllegalStateException("combat action requires server thread"); }

    static EncounterRegion.Point pointOf(Entity entity) { Vec3 c = entity.getBoundingBox().getCenter(); return new EncounterRegion.Point(c.x, c.y, c.z); }

    public OperationRecord.Result intrusionAttack(LiveActorContext context, UUID target, UUID operation,
                                           java.util.function.Consumer<OperationRecord.Result> complete) {
        return intrusionAttacks.intrusionAttack(context, target, operation, complete);
    }

    /** The caller has canceled native damage; resolve before leaving that damage boundary. */
    public boolean interceptMeleeIntrusion(LivingEntity target, DamageSource source) {
        return intrusionAttacks.interceptMeleeIntrusion(target, source);
    }
}
