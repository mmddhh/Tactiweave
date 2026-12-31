package cc.sighs.dndturn.platform.server.projectile;

import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.platform.server.control.SimulationPolicy;
import cc.sighs.dndturn.platform.server.control.SimulationPreparation;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator.*;

final class ProjectileDomains {
    private final ProjectileExecutionCoordinator coordinator;

    ProjectileDomains(ProjectileExecutionCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, UUID> projectileSimulationDomains = new HashMap<>();

    UUID liveProjectileDomain(UUID projectileId) {
        UUID recorded = projectileSimulationDomains.get(projectileId);
        if (recorded == null) return null;
        UUID canonical = coordinator.engine.canonicalEncounterId(recorded);
        if (!coordinator.engine.encounterIds().contains(canonical)) {
            projectileSimulationDomains.remove(projectileId);
            coordinator.persistence.changed();
            return null;
        }
        if (!canonical.equals(recorded)) {
            projectileSimulationDomains.put(projectileId, canonical);
            coordinator.persistence.changed();
        }
        return canonical;
    }

    void revokeEndedProjectileDomains() {
        for (UUID projectileId : Set.copyOf(projectileSimulationDomains.keySet()))
            liveProjectileDomain(projectileId);
    }

    SimulationPreparation prepareArrowSimulation(AbstractArrow arrow) {
        if (coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(arrow.getUUID())) return SimulationPreparation.quarantined();
        if (!(arrow.level() instanceof ServerLevel level)) return SimulationPreparation.advance();
        UUID projectileId = arrow.getUUID();
        UUID domain = liveProjectileDomain(projectileId);
        if (domain == null && !coordinator.host.regions().isEmpty()) {
            Vec3 start = arrow.position();
            Vec3 end = start.add(arrow.getDeltaMovement());
            EncounterRegion.Point from = new EncounterRegion.Point(start.x, start.y, start.z);
            EncounterRegion.Point to = new EncounterRegion.Point(end.x, end.y, end.z);
            double first = Double.POSITIVE_INFINITY;
            String dimension = level.dimension().identifier().toString();
            for (var entry : coordinator.host.regions().entrySet()) {
                EncounterRegion region = entry.getValue();
                if (!region.dimension().equals(dimension)) continue;
                double hit = region.firstIntersectionFraction(from, to);
                if (hit < first || hit == first && domain != null
                    && entry.getKey().compareTo(domain) < 0) {
                    first = hit;
                    domain = entry.getKey();
                }
            }
            if (domain != null) {
                projectileSimulationDomains.put(projectileId, domain);
                coordinator.projectileSources.retainedProjectileHistory.add(projectileId);
                coordinator.persistence.changed();
            }
        }
        if (domain == null) return SimulationPreparation.advance();
        UUID canonical = coordinator.engine.canonicalEncounterId(domain);
        if (!coordinator.engine.encounterIds().contains(canonical)) return SimulationPreparation.advance();
        if (!domain.equals(canonical)) projectileSimulationDomains.put(projectileId, canonical);
        PendingProjectileAttack waiting = coordinator.projectileRecovery.pendingProjectileAttacks.get(projectileId);
        if (waiting != null) {
            UUID sourceCanonical = coordinator.engine.canonicalEncounterId(waiting.sourceEncounterId());
            UUID targetDomain = coordinator.engine.encounterOf(waiting.targetId());
            Entity pendingTarget = level.getEntity(waiting.targetId());
            if (targetDomain == null || !(pendingTarget instanceof LivingEntity living)
                || living.isDeadOrDying()
                || !living.getBoundingBox().inflate(0.3).contains(arrow.position())) {
                coordinator.projectileRecovery.pendingProjectileAttacks.remove(projectileId);
                coordinator.persistence.changed();
                rejectArrowTransit(arrow, canonical, "pending-target-unavailable",
                    "pending arrow collision no longer has a live member at the observed impact");
                return SimulationPreparation.ended();
            }
            if (targetDomain != null
                && (targetDomain.equals(sourceCanonical) || !coordinator.engine.encounterIds().contains(sourceCanonical))
                && targetDomain.equals(coordinator.environment.domain(level))) {
                Entity target = pendingTarget;
                if (target != null) {
                    projectileSimulationDomains.put(projectileId, targetDomain);
                    coordinator.projectileRecovery.pendingProjectileAttacks.remove(projectileId);
                    coordinator.persistence.changed();
                    coordinator.arrowCollisions.handleArrowImpact(arrow, new EntityHitResult(target));
                    if (arrow.isRemoved()) return SimulationPreparation.ended();
                    if (coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(projectileId)) return SimulationPreparation.quarantined();
                    return new SimulationPreparation(SimulationPreparation.Status.CONTACT_HANDLED, "PROJECTILE_CONTACT_HANDLED");
                }
            }
            return new SimulationPreparation(SimulationPreparation.Status.HELD, "PROJECTILE_CONTACT_PENDING");
        }
        // Pure scheduling decision after the owner has completed domain/contact reconciliation.
        // The old return was exactly !canonical.equals(environment.domain(level)).
        return SimulationPreparation.scheduling(SimulationPolicy.entity(new SimulationPolicy.EntityFacts(false, true,
            !canonical.equals(coordinator.environment.domain(level)), false)));
    }

    boolean allowArrowBlockEffects(AbstractArrow arrow, Vec3 from, Vec3 to) {
        coordinator.requireThread();
        if (coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(arrow.getUUID())) return false;
        if (!(arrow.level() instanceof ServerLevel level)) return true;
        UUID recorded = liveProjectileDomain(arrow.getUUID());
        if (recorded == null) return true;
        UUID encounterId = coordinator.engine.canonicalEncounterId(recorded);
        EncounterRegion region = coordinator.host.regions().get(encounterId);
        if (region == null) return true;
        if (!encounterId.equals(coordinator.environment.domain(level))) return false;
        if (!region.intersectsSegment(new EncounterRegion.Point(from.x, from.y, from.z),
            new EncounterRegion.Point(to.x, to.y, to.z))) return true;
        if (arrow.isOnFire()) {
            rejectArrowTransit(arrow, encounterId, "fire", "arrow fire traversal unsupported");
            return false;
        }
        // Block effects run before ProjectileImpactEvent. A closed whitelist avoids invoking
        // a stateful block callback before the rule owner can classify that callback.
        int minX = (int) Math.floor(Math.min(from.x, to.x) - 0.3);
        int maxX = (int) Math.floor(Math.max(from.x, to.x) + 0.3);
        int minY = (int) Math.floor(Math.min(from.y, to.y) - 0.3);
        int maxY = (int) Math.floor(Math.max(from.y, to.y) + 0.3);
        int minZ = (int) Math.floor(Math.min(from.z, to.z) - 0.3);
        int maxZ = (int) Math.floor(Math.max(from.z, to.z) + 0.3);
        double cells = (double) ((long) maxX - minX + 1) * ((long) maxY - minY + 1)
            * ((long) maxZ - minZ + 1);
        if (cells > 512) {
            rejectArrowTransit(arrow, encounterId, "oversized-path",
                "arrow block-effect path exceeds supported sweep");
            return false;
        }
        for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++) {
                if (!region.containsBlock(x, y, z)) continue;
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.hasChunkAt(pos) || !level.getBlockState(pos).isAir()
                    || !level.getFluidState(pos).isEmpty()) {
                    rejectArrowTransit(arrow, encounterId, pos.toShortString(),
                        "arrow block/fluid traversal unsupported at " + pos.toShortString());
                    return false;
                }
            }
        return true;
    }

    private void rejectArrowTransit(AbstractArrow arrow, UUID encounterId, String key, String reason) {
        ProjectileOrigin origin = coordinator.projectileSources.projectileOrigins.get(arrow.getUUID());
        UUID operationId = UUID.nameUUIDFromBytes(("dndturn:arrow-transit:" + arrow.getUUID()
            + ':' + key).getBytes(StandardCharsets.UTF_8));
        coordinator.engine.rejectCausalProjectileEffect(encounterId, operationId,
            origin == null || origin.ownerId() == null ? arrow.getUUID() : origin.ownerId(),
            arrow.getUUID(), null, coordinator.host.clock(), reason);
        arrow.discard();
        coordinator.host.sync(coordinator.engine.stateView(encounterId));
    }

    UUID recordedDomain(UUID id) { return projectileSimulationDomains.get(id); }

    Map<UUID, UUID> domains() { return Map.copyOf(projectileSimulationDomains); }
}
