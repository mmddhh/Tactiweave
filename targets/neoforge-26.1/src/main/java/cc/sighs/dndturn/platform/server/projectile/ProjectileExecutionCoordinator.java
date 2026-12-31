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

    public boolean ownsItemProjectile(ServerPlayer player,net.minecraft.world.entity.projectile.Projectile projectile) {
        return projectileSources.ownsItemProjectile(player, projectile);
    }

    public net.minecraft.world.entity.projectile.ProjectileDeflection itemProjectileImpact(
        net.minecraft.world.entity.projectile.Projectile projectile,HitResult hit,
        java.util.function.Supplier<net.minecraft.world.entity.projectile.ProjectileDeflection> original) {
        return itemCollisions.itemProjectileImpact(projectile, hit, original);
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
