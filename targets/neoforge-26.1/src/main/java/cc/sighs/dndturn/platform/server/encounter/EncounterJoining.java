package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.StateView;
import java.util.ArrayList;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.world.WorldSimulationCoordinator;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

final class EncounterJoining {
    private final EncounterLifecycleCoordinator coordinator;

    EncounterJoining(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    void joinGeneratedMob(ServerPlayer owner, Mob mob, UUID encounter, UUID summonStep) {
        coordinator.requireThread();
        if (!encounter.equals(coordinator.engine.encounterOf(owner.getUUID())) || mob.level() != owner.level()
            || mob.isRemoved() || !mob.isAlive()) throw new IllegalStateException("spawn membership context changed");
        var center = mob.getBoundingBox().getCenter();
        if (!coordinator.engine.stateView(encounter).region().containsPoint(center.x, center.y, center.z))
            throw new IllegalStateException("spawn outside encounter");
        UUID existing = coordinator.engine.encounterOf(mob.getUUID());
        if (existing != null && !existing.equals(encounter)) throw new IllegalStateException("spawn already belongs to another encounter");
        if (coordinator.actorStates.content().admit(encounter, mob, coordinator.actorStates,
                movement -> summonStep != null ? coordinator.engine.joinSummon(encounter, mob.getUUID(), movement, summonStep, owner.getUUID())
                : coordinator.engine.join(encounter, mob.getUUID(), movement))) {
            coordinator.vanillaEffects.capture(mob);
            coordinator.persistence.changed();
            coordinator.sync(coordinator.engine.stateView(encounter));
        }
    }

    void reconcileMemberLocations() {
        coordinator.requireThread();
        for (UUID encounterId : coordinator.engine.encounterIds()) {
            if (coordinator.recovering(encounterId)) continue;
            StateView state = coordinator.engine.stateView(encounterId);
            for (UUID memberId : state.members().keySet()) {
                Entity member = null;
                for (ServerLevel level : coordinator.server.getAllLevels()) {
                    member = level.getEntity(memberId);
                    if (member != null) break;
                }
                if (member == null) continue;
                if (member instanceof Mob mob) pullHostile(mob);
                if (!state.region().dimension().equals(member.level().dimension().identifier().toString())) {
                    coordinator.encounterDepartures.leave(memberId);
                    continue;
                }
            }
        }
    }

    void pullHostile(Mob mob) {
        coordinator.requireThread();
        if (mob == null || mob.isRemoved() || !mob.isAlive()) return;
        LivingEntity target = mob.getTarget();
        if (target == null || target == mob || !target.isAlive() || target.isRemoved()
            || target.level() != mob.level() || coordinator.resolve(target.getUUID()) != target
            || coordinator.resolve(mob.getUUID()) != mob) return;
        UUID sourceDomain = coordinator.engine.encounterOf(mob.getUUID());
        UUID targetDomain = coordinator.engine.encounterOf(target.getUUID());
        if (coordinator.recovering(sourceDomain) || coordinator.recovering(targetDomain)) return;
        if (sourceDomain == null && targetDomain == null) return;
        if (sourceDomain != null && targetDomain != null && !sourceDomain.equals(targetDomain)) {
            if (coordinator.mergeMigration.pendingMerges.values().stream().noneMatch(plan -> plan.encounters().contains(sourceDomain)
                    && plan.encounters().contains(targetDomain))) {
                coordinator.mergeMigration.queueMerge(coordinator.engine.requestCausalMerge(sourceDomain, targetDomain));
                coordinator.persistence.changed();
            }
            return;
        }
        UUID domain = sourceDomain == null ? targetDomain : sourceDomain;
        if (!coordinator.engine.stateView(domain).region().dimension().equals(mob.level().dimension().identifier().toString())) return;
        // A player's participation still requires the consent / attack-intrusion paths.
        if (targetDomain == null && target instanceof ServerPlayer) return;
        boolean changed = false;
        if (sourceDomain == null && coordinator.actorStates.content().admit(domain, mob, coordinator.actorStates,
                budget -> coordinator.engine.join(domain, mob.getUUID(), budget))) {
            coordinator.vanillaEffects.capture(mob); changed = true;
        }
        if (targetDomain == null && coordinator.actorStates.content().admit(domain, target, coordinator.actorStates,
                budget -> coordinator.engine.join(domain, target.getUUID(), budget))) {
            coordinator.vanillaEffects.capture(target); changed = true;
        }
        if (!coordinator.engine.isHostile(domain, mob.getUUID(), target.getUUID())
            || !coordinator.engine.isHostile(domain, target.getUUID(), mob.getUUID())) {
            coordinator.engine.setHostile(domain, mob.getUUID(), target.getUUID(), true);
            coordinator.engine.setHostile(domain, target.getUUID(), mob.getUUID(), true);
            changed = true;
        }
        if (changed) {
            coordinator.persistence.changed();
            coordinator.sync(coordinator.engine.stateView(domain));
            coordinator.host.syncBodyStateTransitions();
        }
    }

    boolean admitIntruder(UUID attackerId, UUID targetId) {
        coordinator.requireThread();
        if (attackerId.equals(targetId)) return false;
        UUID encounterId = coordinator.engine.encounterOf(targetId);
        if (encounterId == null || coordinator.recovering(encounterId) || coordinator.engine.encounterOf(attackerId) != null) return false;
        if (!(coordinator.resolve(attackerId) instanceof LivingEntity attacker)
                || !coordinator.actorStates.content().admit(encounterId, attacker, coordinator.actorStates,
                    budget -> coordinator.engine.join(encounterId, attackerId, budget))) return false;
        coordinator.vanillaEffects.capture(attacker);
        coordinator.engine.setHostile(encounterId, attackerId, targetId, true);
        coordinator.engine.setHostile(encounterId, targetId, attackerId, true);
        coordinator.persistence.changed();
        reanchor(encounterId);
        coordinator.sync(coordinator.engine.stateView(encounterId));
        coordinator.host.syncBodyStateTransitions();
        return true;
    }

    void reanchor(UUID encounterId) {
        coordinator.requireThread();
        if (coordinator.encounterCleanup.stopping.contains(encounterId) || coordinator.encounterCleanup.pendingStops.contains(encounterId)) return;
        StateView state = coordinator.engine.stateView(encounterId);
        EncounterRegion current = state.region();
        if (current == null) return;
        // Session-captured settings, not live config, so an active session does not change meaning when config reloads.
        CombatPersistenceEnvelope.CapturedSettings settings = coordinator.settingsFor(encounterId);
        List<ServerPlayer> players = new ArrayList<>();
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (UUID id : state.members().keySet()) {
            ServerPlayer p = coordinator.server.getPlayerList().getPlayer(id);
            if (p == null || !p.level().dimension().identifier().toString().equals(current.dimension())) continue;
            players.add(p);
            var center = p.getBoundingBox().getCenter();
            minX = Math.min(minX, center.x); minY = Math.min(minY, center.y); minZ = Math.min(minZ, center.z);
            maxX = Math.max(maxX, center.x); maxY = Math.max(maxY, center.y); maxZ = Math.max(maxZ, center.z);
        }
        if (players.isEmpty()) return;
        double horizontal = settings.discoveryHorizontal(), vertical = settings.discoveryVertical();
        EncounterRegion.Discovery discovery = new EncounterRegion.Discovery(
            minX - horizontal, minY - vertical, minZ - horizontal,
            maxX + horizontal, maxY + vertical, maxZ + horizontal);
        // Prepare and validate the complete replacement before mutating any authoritative or derived owner.
        EncounterRegion next;
        try {
            next = MinecraftRegionSampler.capturePlayers(players.get(0).level(), players.get(0),
                discovery, players, settings.regionRadius(), Math.addExact(current.version(), 1),
                settings.maxSampledChunks(), settings.maxAnchors());
        } catch (MinecraftRegionSampler.SamplingDeferred samplingFailure) {
            // Bounded, expected sampling failure (unloaded chunk / too large): keep the previous field.
            DebugDiagnostics.log("FIELD_REANCHOR_DEFERRED", () -> "encounter=" + encounterId
                + " reason=" + samplingFailure.getMessage());
            return;
        }
        if (current.sameContent(next)) return;
        var binding = WorldSimulationCoordinator.prepareBinding(next);
        if (!coordinator.world.scheduledTicks().canRebindMerge(Set.of(encounterId), next)) {
            DebugDiagnostics.log("FIELD_REANCHOR_DEFERRED", () -> "encounter=" + encounterId
                + " reason=held tick owner is not loaded");
            return;
        }
        // Commit: authoritative region first, then derived owners, then observers.
        coordinator.engine.updateRegion(encounterId, next);
        try {
            coordinator.world.bind(encounterId, binding);
            coordinator.world.scheduledTicks().rebindRegion(encounterId);
        } catch (RuntimeException failure) {
            // The rule commit already happened. Release the session, never claim a rollback.
            coordinator.encounterCleanup.pendingStops.add(encounterId);
            coordinator.persistence.changed();
            try { coordinator.encounterCleanup.stop(encounterId); }
            catch (RuntimeException releaseFailure) { failure.addSuppressed(releaseFailure); }
            throw new IllegalStateException("field committed but owner migration failed; encounter release attempted", failure);
        }
        coordinator.persistence.changed();
        coordinator.sync(coordinator.engine.stateView(encounterId));
    }
}
