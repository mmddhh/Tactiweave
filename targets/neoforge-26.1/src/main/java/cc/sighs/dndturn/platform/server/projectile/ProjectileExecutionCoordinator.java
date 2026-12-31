package cc.sighs.dndturn.platform.server.projectile;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.platform.server.damage.DamageResolution;
import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.domain.spatial.GridCell;
import cc.sighs.dndturn.platform.server.actor.ActorStateAuthority;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.dndturn.platform.server.persistence.EncounterPersistence;
import cc.sighs.dndturn.platform.server.world.EnvironmentScheduler;
import cc.sighs.dndturn.platform.server.control.SimulationPreparation;
import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.action.AbilityExecutors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/** Owns launch evidence, simulation leases, pending contacts, quarantine and their recovery. */
public final class ProjectileExecutionCoordinator {
    final ProjectileSources projectileSources = new ProjectileSources(this);
    final ProjectileDomains projectileDomains = new ProjectileDomains(this);
    private final ItemCollisions itemCollisions = new ItemCollisions(this);
    final ArrowCollisions arrowCollisions = new ArrowCollisions(this);
    final ProjectileRecovery projectileRecovery = new ProjectileRecovery(this);
    final ProjectileQuarantine projectileQuarantine = new ProjectileQuarantine(this);

    public interface Host {
        cc.sighs.dndturn.platform.server.effect.vanilla.VanillaEffectRoundController.ApplicationScope applications(java.util.function.Supplier<cc.sighs.dndturn.domain.encounter.operation.OperationRecord.Snapshot> root, java.util.List<LivingEntity> targets);
        cc.sighs.dndturn.platform.server.damage.DamageAttempt damageAttempt();
        long clock();
        Map<UUID, EncounterRegion> regions();
        boolean knockback(UUID encounter);
        void enterOutcome();
        void exitOutcome();
        void flushOutcome();
        OperationRecord.Snapshot operationSnapshot(UUID operationId, UUID parentId, UUID encounterId,
            UUID owner, UUID source, UUID target, long tick, long version, GridCell sourceCell,
            GridCell targetCell, OperationRecord.Kind kind);
        void sync(StateView state);
        UUID encounterAtBlock(ServerLevel level, BlockPos pos);
        boolean isEntityInsidePausedRegion(Entity entity);
        void queueMerge(EncounterAuthority.MergePlan plan);
        Entity resolve(UUID id);
    }
    static final Logger LOGGER = LogUtils.getLogger();
    final MinecraftServer server;
    final EncounterAuthority engine;
    final UUID generation;
    final ActorStateAuthority actorStates;
    final EnvironmentScheduler environment;
    final EncounterPersistence persistence;
    final DamageResolution damageResolution;
    final Host host;

    public ProjectileExecutionCoordinator(MinecraftServer server, EncounterAuthority engine, UUID generation,
            ActorStateAuthority actors, EnvironmentScheduler environment, EncounterPersistence persistence,
            DamageResolution damageResolution, Host host) {
        this.server = server; this.engine = engine; this.generation = generation; this.actorStates = actors;
        this.environment = environment; this.persistence = persistence; this.damageResolution = damageResolution; this.host = host;
    }

    /** A verified collision waits here until its source and target domains merge. */
    record PendingProjectileAttack(UUID targetId, UUID sourceEncounterId) {}

    /** Capture the shooter while it is still resolvable; reloading never overwrites old evidence. */
    public void captureArrowOrigin(AbstractArrow arrow, boolean loadedFromDisk) {
        projectileSources.captureArrowOrigin(arrow, loadedFromDisk);
    }

    public void captureSnowballOrigin(net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball ball, boolean loaded) {
        projectileSources.captureSnowballOrigin(ball, loaded);
    }

    public void captureItemProjectile(net.minecraft.world.entity.projectile.Projectile projectile, boolean loaded) {
        projectileSources.captureItemProjectile(projectile, loaded);
    }

    public interface MobImpact {
        String impact(LiveActorContext actor, OperationRecord.Snapshot contact, Projectile projectile, HitResult hit,
                    CombatPersistenceEnvelope.MobShot shot, int roundTicks);
    }

    public boolean launch(LiveActorContext actor, ActionExecutionCoordinator.Execution execution,
                          LivingEntity target, Projectile projectile, String action) {
        requireThread();
        actor.verifyCurrent();
        var root = execution.snapshot();
        UUID domain = root.encounterId();
        UUID operation = execution.actionOperation();
        var pending = engine.pendingOperation(domain, operation);
        var owner = actorStates.content().participant(domain, actor.id());
        var victim = actorStates.content().participant(domain, target.getUUID());
        if (pending == null || !root.operationId().equals(pending.parentId()) || !actor.id().equals(pending.owner())
                || pending.kind() != OperationRecord.Kind.ATTACK || !(AbilityExecutors.resolve(root.intent()) instanceof MobImpact)
                || owner == null || victim == null || projectile.getOwner() != actor.body()
                || actor.level().getEntity(target.getUUID()) != target || !target.isAlive()
                || projectile.level() != actor.level() || !actor.level().hasChunkAt(projectile.blockPosition())
                || !domain.equals(host.encounterAtBlock(actor.level(), projectile.blockPosition()))
                || !actor.level().getWorldBorder().isWithinBounds(projectile.getBoundingBox())) return false;
        var stamp = UUID.randomUUID();
        projectile.getPersistentData().putString("dndturn:shot", stamp.toString());
        if (!actor.level().addFreshEntity(projectile) || actor.level().getEntity(projectile.getUUID()) != projectile) return false;
        UUID id = projectile.getUUID();
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType()).toString();
        var shot = new CombatPersistenceEnvelope.MobShot(stamp, owner.continuity(), target.getUUID(), victim.continuity(), action, null);
        projectileSources.projectileOrigins.put(id, new ProjectileOrigin(id, actor.id(), operation, domain,
                owner.dimension(), host.clock(), 0, root.intent().behaviorId(), type, false, true, false));
        projectileSources.projectileAbilities.put(id, new CombatPersistenceEnvelope.ProjectileAbility(root.operationId(), root.intent(), shot));
        projectileSources.retainedProjectileHistory.add(id);
        projectileDomains.projectileSimulationDomains.put(id, domain);
        persistence.changed();
        return true;
    }

    /** Only a paid arrow from the selected defender can turn a fireball back on its launcher. */
    boolean deflect(AbstractArrow arrow, ProjectileOrigin arrowOrigin,
                    net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball ball, UUID domain) {
        var id = ball.getUUID();
        var ability = projectileSources.projectileAbilities.get(id);
        var launch = projectileSources.origin(id);
        var attack = engine.resultFor(domain, arrowOrigin.rootOperationId());
        if (ability == null || ability.shot() == null || launch == null || attack == null
                || !attack.snapshot().owner().equals(arrowOrigin.ownerId())
                || attack.outcome() != OperationRecord.Outcome.COMPLETED
                || !domain.equals(liveProjectileDomain(id)) || isProjectileQuarantined(id)
                || !ball.isAlive() || arrow.level() != ball.level() || ball.level().getEntity(id) != ball
                || !(arrow.getOwner() instanceof ServerPlayer shooter) || !shooter.isAlive()
                || !arrowOrigin.ownerId().equals(shooter.getUUID())
                || arrowOrigin.launchTrace() != null && !launch.ownerId().equals(arrowOrigin.launchTrace().targetId()))
            return false;
        var shot = ability.shot();
        if (!shot.action().equals("fireball") || shot.deflection() != null || !shot.target().equals(shooter.getUUID())
                || !actorStates.content().bound(domain, new LiveActorContext(shooter), shot.targetContinuity())
                || !engine.isHostile(domain, shooter.getUUID(), launch.ownerId())
                    && !engine.isHostile(domain, launch.ownerId(), shooter.getUUID())
                || !validOwner(ball, domain, shot, launch)
                || !shot.continuity().toString().equals(ball.getPersistentData().getStringOr("dndturn:shot", ""))) return false;
        UUID operation = ArrowCollisions.arrowOperationId(arrow.getUUID(), id);
        if (engine.resultFor(domain, operation) != null) { arrow.discard(); return true; }
        try {
            var returned = new CombatPersistenceEnvelope.MobShot(shot.continuity(), shot.ownerContinuity(),
                    shot.target(), shot.targetContinuity(), shot.action(), operation);
            if (!ball.deflect(net.minecraft.world.entity.projectile.ProjectileDeflection.MOMENTUM_DEFLECT, arrow,
                    net.minecraft.world.entity.EntityReference.of(shooter), true) || ball.getOwner() != shooter) throw new IllegalStateException("deflection owner unavailable");
            engine.recordCausalProjectileContact(domain, operation, shooter.getUUID(), arrow.getUUID(), id,
                    host.clock(), OperationRecord.Outcome.COMPLETED, "fireball deflected by arrow");
            projectileSources.projectileAbilities.put(id, new CombatPersistenceEnvelope.ProjectileAbility(
                    ability.root(), ability.invocation(), returned));
            persistence.changed();
            arrow.discard();
        } catch (RuntimeException failure) {
            quarantineProjectile(id, domain, shooter.getUUID(), "uncertain fireball deflection");
            quarantineProjectile(arrow.getUUID(), domain, id, "uncertain deflecting arrow");
        }
        return true;
    }

    private boolean validOwner(Projectile projectile, UUID domain, CombatPersistenceEnvelope.MobShot shot,
                               ProjectileOrigin origin) {
        if (!(projectile.level().getEntity(origin.ownerId()) instanceof LivingEntity launcher) || !launcher.isAlive()
                || !actorStates.content().bound(domain, new LiveActorContext(launcher), shot.ownerContinuity())) return false;
        if (shot.deflection() == null) return projectile.getOwner() == launcher;
        var contact = engine.resultFor(domain, shot.deflection());
        return projectile instanceof net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball
                && contact != null && contact.outcome() == OperationRecord.Outcome.COMPLETED
                && contact.snapshot().kind() == OperationRecord.Kind.ENVIRONMENT
                && projectile.getUUID().equals(contact.snapshot().target())
                && shot.target().equals(contact.snapshot().owner())
                && projectile.level().getEntity(shot.target()) instanceof ServerPlayer shooter
                && shooter == projectile.getOwner() && shooter.isAlive()
                && actorStates.content().bound(domain, new LiveActorContext(shooter), shot.targetContinuity());
    }

    public boolean confirmedReturn(Projectile ball, UUID domain, LivingEntity launcher,
                                   cc.sighs.dndturn.domain.mob.MobAction action) {
        requireThread();
        var ability = projectileSources.projectileAbilities.get(ball.getUUID());
        var origin = projectileSources.origin(ball.getUUID());
        var definition = actorStates.content().configuredMob(domain, launcher);
        return ability != null && ability.shot() != null && ability.shot().deflection() != null
                && origin != null && launcher.getUUID().equals(origin.ownerId())
                && definition != null && definition.actions().contains(action)
                && (action.id().equals("fireball") || action.id().equals("burst"))
                && validOwner(ball, domain, ability.shot(), origin);
    }

    public SimulationPreparation validateFlight(Entity entity, UUID domain) {
        requireThread();
        var id = entity.getUUID();
        var ability = projectileSources.projectileAbilities.get(id);
        if (ability == null || ability.shot() == null) return SimulationPreparation.advance();
        var shot = ability.shot();
        var origin = projectileSources.origin(id);
        if (domain == null) {
            entity.discard();
            return SimulationPreparation.ended();
        }
        if (!(entity instanceof Projectile projectile) || !(entity.level() instanceof ServerLevel level)
                || origin == null || !origin.dimension().equals(level.dimension().identifier().toString())
                || !origin.ammoId().equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString())
                || !shot.continuity().toString().equals(entity.getPersistentData().getStringOr("dndturn:shot", ""))
                || !validOwner(projectile, domain, shot, origin)) {
            quarantineProjectile(id, domain, shot.target(), "projectile identity or source changed during flight");
            return SimulationPreparation.quarantined();
        }
        if (shot.action().equals("bullet") && (!(level.getEntity(shot.target()) instanceof LivingEntity target)
                || !target.isAlive() || !actorStates.content().bound(domain, new LiveActorContext(target), shot.targetContinuity())
                || !engine.isHostile(domain, origin.ownerId(), shot.target()) && !engine.isHostile(domain, shot.target(), origin.ownerId()))) {
            entity.discard();
            return SimulationPreparation.ended();
        }
        return SimulationPreparation.advance();
    }

    private void mobImpact(Projectile projectile, HitResult hit, CombatPersistenceEnvelope.ProjectileAbility ability) {
        var id = projectile.getUUID();
        var domain = projectileDomains.liveProjectileDomain(id);
        var origin = projectileSources.origin(id);
        if (isProjectileQuarantined(id)) return;
        if (domain == null) { projectile.discard(); return; }
        if (!domain.equals(environment.domain(projectile.level()))) return;
        var shot = ability.shot();
        UUID target = hit instanceof net.minecraft.world.phys.EntityHitResult eh ? eh.getEntity().getUUID() : null;
        UUID operation = ArrowCollisions.arrowOperationId(id, null);
        if (engine.resultFor(domain, operation) != null) { projectile.discard(); return; }
        boolean admitted = false;
        host.enterOutcome();
        try {
            if (origin == null || !(projectile.level() instanceof ServerLevel level)
                    || !(level.getEntity(origin.ownerId()) instanceof LivingEntity body) || !body.isAlive()
                    || !validOwner(projectile, domain, shot, origin) || !origin.dimension().equals(level.dimension().identifier().toString())
                    || !origin.ammoId().equals(BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType()).toString())
                    || !shot.continuity().toString().equals(projectile.getPersistentData().getStringOr("dndturn:shot", ""))
                    || !domain.equals(host.encounterAtBlock(level, BlockPos.containing(hit.getLocation())))
                    || !(AbilityExecutors.resolve(ability.invocation()) instanceof MobImpact adapter))
                throw new IllegalStateException("projectile source or impact domain changed");
            var contact = new OperationRecord.Snapshot(operation, origin.rootOperationId(), domain, origin.ownerId(), id,
                    target, host.clock(), engine.stateView(domain).version(), null, null, OperationRecord.Kind.ENVIRONMENT, generation);
            if (!engine.beginCausalItemImpact(origin, contact)) throw new IllegalStateException("impact admission denied");
            admitted = true;
            int cursor = engine.resultCursor(domain);
            var observation = adapter.impact(actorStates.context(body), contact, projectile, hit, shot, engine.roundTime(domain).ticks());
            var result = engine.childOutcome(contact, cursor, OperationRecord.Outcome.COMPLETED);
            engine.publish(domain, operation, 0, result.outcome(), shot.action() + " impact" + observation, 0, result.damage(), true);
            projectile.discard();
        } catch (RuntimeException failure) {
            quarantineProjectile(id, domain, target, "unable to reconcile mob projectile impact");
            if (admitted && engine.pendingOperation(domain, operation) != null)
                engine.publish(domain, operation, 0, OperationRecord.Outcome.UNKNOWN, "uncertain projectile impact", 0, 0, true);
            LOGGER.warn("Quarantined projectile {}", id, failure);
        } finally {
            host.exitOutcome();
            host.flushOutcome();
            if (engine.encounterIds().contains(domain)) host.sync(engine.stateView(domain));
        }
    }

    public boolean ownsItemProjectile(ServerPlayer player,net.minecraft.world.entity.projectile.Projectile projectile) {
        return projectileSources.ownsItemProjectile(player, projectile);
    }

    public net.minecraft.world.entity.projectile.ProjectileDeflection itemProjectileImpact(
        net.minecraft.world.entity.projectile.Projectile projectile,HitResult hit,
        java.util.function.Supplier<net.minecraft.world.entity.projectile.ProjectileDeflection> original) {
        var ability = projectileSources.projectileAbilities.get(projectile.getUUID());
        if (ability != null && ability.shot() != null) {
            mobImpact(projectile, hit, ability);
            return net.minecraft.world.entity.projectile.ProjectileDeflection.NONE;
        }
        return itemCollisions.itemProjectileImpact(projectile, hit, original);
    }

    public boolean waterContact(Projectile potion, LivingEntity target) {
        requireThread();
        return itemCollisions.waterContact(potion, target);
    }

    public boolean handleSnowballImpact(net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball ball, HitResult hit) {
        return itemCollisions.handleSnowballImpact(ball, hit);
    }

    public void noteArrowLeave(Entity arrow) {
        projectileRecovery.noteArrowLeave(arrow);
    }

    /** Scheduling is revocable; immutable launch evidence is retained independently. */
    public UUID liveProjectileDomain(UUID projectileId) {
        return projectileDomains.liveProjectileDomain(projectileId);
    }

    public void revokeEndedProjectileDomains() {
        projectileDomains.revokeEndedProjectileDomains();
    }

    /** Called by the fixed-version entity gate before an arrow's collision or despawn logic. */
    public SimulationPreparation prepareArrowSimulation(AbstractArrow arrow) {
        return projectileDomains.prepareArrowSimulation(arrow);
    }

    /** Called before the fixed-version arrow path applies block/fluid effects. */
    public boolean allowArrowBlockEffects(AbstractArrow arrow, Vec3 from, Vec3 to) {
        return projectileDomains.allowArrowBlockEffects(arrow, from, to);
    }

    /** Intercept before vanilla deflection, ignition, hurt, and arrow destruction. */
    public boolean handleArrowImpact(AbstractArrow arrow, HitResult hit) {
        var ability = projectileSources.projectileAbilities.get(arrow.getUUID());
        if (ability != null && ability.shot() != null) {
            mobImpact(arrow, hit, ability);
            return true;
        }
        return arrowCollisions.handleArrowImpact(arrow, hit);
    }

    public void quarantineProjectile(UUID projectile, UUID encounter, UUID target, String reason) {
        projectileQuarantine.quarantineProjectile(projectile, encounter, target, reason);
    }

    public boolean isProjectileQuarantined(UUID projectile) {
        return projectileQuarantine.isProjectileQuarantined(projectile);
    }

    public void restore(CombatPersistenceEnvelope saved) {
        projectileRecovery.restore(saved);
    }

    public void auditAbilityRecovery(UUID encounter) {
        projectileRecovery.auditAbilityRecovery(encounter);
    }

    public int reconcilePending(UUID encounterId) {
        return projectileRecovery.reconcilePending(encounterId);
    }

    public Map<UUID, CombatPersistenceEnvelope.PendingProjectileAttack> pendingSnapshot() {
        return projectileRecovery.pendingSnapshot();
    }

    public ProjectileOrigin origin(UUID id) {
        return projectileSources.origin(id);
    }

    public UUID recordedDomain(UUID id) {
        return projectileDomains.recordedDomain(id);
    }

    public boolean hasPendingContact(UUID id) {
        return projectileRecovery.hasPendingContact(id);
    }

    public Map<UUID, ProjectileOrigin> origins() {
        return projectileSources.origins();
    }

    public Map<UUID, UUID> domains() {
        return projectileDomains.domains();
    }

    public Map<UUID, CombatPersistenceEnvelope.QuarantinedProjectile> quarantines() {
        return projectileQuarantine.quarantines();
    }

    public Map<UUID, CombatPersistenceEnvelope.ProjectileAbility> abilities() {
        return projectileSources.abilities();
    }

    void requireThread() { if (!server.isSameThread()) throw new IllegalStateException("server thread required"); }

    public void expireOrigins(long retention) {
        projectileSources.expireOrigins(retention);
    }
}
