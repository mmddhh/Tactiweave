package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.encounter.ConsentWindow;
import cc.sighs.dndturn.domain.encounter.EncounterRegion;
import cc.sighs.dndturn.domain.encounter.StartDisposition;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.encounter.EncounterLifecycleCoordinator.*;

final class EncounterOpening {
    private final EncounterLifecycleCoordinator coordinator;

    EncounterOpening(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, StartRequestReceipt> startReceipts = new HashMap<>();

    StartResult requestStart(ServerPlayer player, UUID operationId) {
        coordinator.requireThread();
        coordinator.encounterDepartures.rejectExitIdReuse(operationId);
        StartRequestReceipt prior = startReceipts.get(operationId);
        if (prior != null) {
            if (!prior.owner().equals(player.getUUID())) throw new IllegalStateException("start operation ID payload conflict");
            UUID canonical = coordinator.engine.canonicalEncounterId(prior.encounterId());
            if (!coordinator.engine.encounterIds().contains(canonical))
                return new StartResult(StartDisposition.CLOSED, null, "start request already completed and its encounter ended");
            coordinator.sync(coordinator.engine.stateView(canonical));
            return new StartResult(StartDisposition.STARTED, coordinator.engine.stateView(canonical), "started");
        }
        if (coordinator.consent.view(operationId) == null && (coordinator.persistence.recoveryFailed() || coordinator.isMember(player.getUUID())))
            throw new IllegalStateException("player is unavailable for a new consent request");
        coordinator.encounterDepartures.rejectExitIdReuse(operationId);
        coordinator.consent.request(player, operationId);
        StartRequestReceipt started = startReceipts.get(operationId);
        if (started != null) return new StartResult(StartDisposition.STARTED,
            coordinator.engine.stateView(coordinator.engine.canonicalEncounterId(started.encounterId())), "started");
        ConsentWindow.View window = coordinator.consent.view(operationId);
        return new StartResult(window != null && window.status() == ConsentWindow.Status.WAITING
            ? StartDisposition.WAITING : StartDisposition.FAILED, null, coordinator.consent.reason(operationId));
    }

    EncounterRegion sampleConsentRegion(ServerPlayer player, EncounterRegion.Discovery captured) {
        Vec3 center = player.getBoundingBox().getCenter();
        var discovery = captured == null ? new EncounterRegion.Discovery(
            center.x - coordinator.config.discoveryHorizontal(), center.y - coordinator.config.discoveryVertical(), center.z - coordinator.config.discoveryHorizontal(),
            center.x + coordinator.config.discoveryHorizontal(), center.y + coordinator.config.discoveryVertical(), center.z + coordinator.config.discoveryHorizontal()) : captured;
        return MinecraftRegionSampler.capturePlayers(player.level(), player, discovery, List.of(player),
            coordinator.config.regionRadius(), 1, coordinator.config.maxSampledChunks(), coordinator.config.maxAnchors());
    }

    void commitConsentedEncounter(ServerPlayer anchor, EncounterRegion region, Set<UUID> players, Map<UUID, UUID> requestOwners) {
        StateView state = beginEncounter(anchor, region, players);
        requestOwners.forEach((id, owner) -> startReceipts.put(id, new StartRequestReceipt(owner, state.id())));
        coordinator.persistence.changed();
        try {
            coordinator.world.scheduledTicks().captureAll(anchor.level());
            // Install lifecycle-owned group effects before publishing the first usable turn.
            for (UUID member : state.members().keySet())
                if (coordinator.resolve(member) instanceof LivingEntity living) coordinator.vanillaEffects.capture(living);
        } catch (RuntimeException failure) {
            // Rules and receipts are already committed. Keep the encounter noninteractive
            // until the next pre-world audit retries platform preparation; never cancel START.
            coordinator.recoveryAudit.recoveryPending.add(state.id());
            EncounterLifecycleCoordinator.LOGGER.error("Encounter {} committed but queue capture needs recovery", state.id(), failure);
        }
        coordinator.sync(state);
    }

    private StateView beginEncounter(ServerPlayer initiator,
                                                 EncounterRegion region, Set<UUID> approvedPlayers) {
        coordinator.requireThread();
        if (coordinator.persistence.recoveryFailed()) throw new IllegalStateException("combat save needs recovery before new encounters");
        if (coordinator.isMember(initiator.getUUID())) throw new IllegalStateException("player already in an encounter");
        ServerLevel level = initiator.level();
        EncounterRegion.Discovery discovery = region.discovery();
        for (ServerPlayer player : coordinator.server.getPlayerList().getPlayers()) {
            if (!approvedPlayers.contains(player.getUUID()) && player.level() == level
                && region.containsPoint(EncounterLifecycleCoordinator.pointOf(player).x(), EncounterLifecycleCoordinator.pointOf(player).y(), EncounterLifecycleCoordinator.pointOf(player).z()))
                throw new IllegalStateException("another player is inside the proposed encounter region");
        }
        Set<UUID> members = new HashSet<>();
        for (UUID playerId : approvedPlayers) {
            ServerPlayer player = coordinator.server.getPlayerList().getPlayer(playerId);
            if (player == null || !player.isAlive() || player.level() != level)
                throw new IllegalStateException("consenting player became unavailable");
            var point = EncounterLifecycleCoordinator.pointOf(player);
            if (!region.containsPoint(point.x(), point.y(), point.z()))
                throw new IllegalStateException("consenting player left the proposed region");
            // Already participating players consent to the new proposal but remain in their
            // authoritative encounter until the shared safe merge boundary commits.
            if (!coordinator.isMember(playerId)) members.add(playerId);
        }
        // Non-hostile mobs do not join; pull in only mobs already hostile to a participating player.
        AABB search = new AABB(discovery.minX(), discovery.minY(), discovery.minZ(),
            discovery.maxX(), discovery.maxY(), discovery.maxZ());
        Map<UUID, UUID> initialHostility = new HashMap<>();
        for (Mob mob : level.getEntitiesOfClass(Mob.class, search, candidate ->
                candidate.isAlive() && candidate.getTarget() instanceof ServerPlayer target
                    && members.contains(target.getUUID()))) {
            if (coordinator.engine.encounterOf(mob.getUUID()) == null && members.add(mob.getUUID())) {
                initialHostility.put(mob.getUUID(), mob.getTarget().getUUID());
            }
        }
        UUID encounterId = UUID.randomUUID();
        long nextSequence = coordinator.projections.nextSequence();
        var captured = CombatPersistenceEnvelope.CapturedSettings.from(coordinator.config);
        // Session settings must exist before beginCandidate fires the turn-start observer, because
        // that observer re-anchors the field through settingsFor.
        var content = coordinator.actorStates.content();
        try {
            Map<UUID, Integer> budgets = new HashMap<>();
            for (UUID member : members) {
                Entity entity = coordinator.resolve(member);
                if (entity == null) throw new IllegalStateException("participant unavailable at encounter start");
                content.capture(encounterId, entity, coordinator.actorStates);
                budgets.put(member, content.movement(encounterId, entity));
            }
            coordinator.capturedSettings.put(encounterId, captured);
            coordinator.engine.beginCandidate(encounterId, region, members, budgets, coordinator.config.time());
        } catch (RuntimeException failure) {
            if (!coordinator.engine.encounterIds().contains(encounterId)) {
                content.release(encounterId);
                coordinator.capturedSettings.remove(encounterId);
            }
            throw failure;
        }
        for (Map.Entry<UUID, UUID> relation : initialHostility.entrySet()) {
            coordinator.engine.setHostile(encounterId, relation.getKey(), relation.getValue(), true);
            coordinator.engine.setHostile(encounterId, relation.getValue(), relation.getKey(), true);
        }
        coordinator.projections.bind(encounterId, nextSequence);
        // The first turn observer may already have expanded the field to all consenting players.
        coordinator.world.bind(encounterId, coordinator.engine.stateView(encounterId).region());
        // Merge planning runs at beforeLevelTick. Queue capture follows the receipt commit.
        return coordinator.engine.stateView(encounterId);
    }

    Map<UUID, CombatPersistenceEnvelope.StartReceipt> startReceipts() {
        Map<UUID, CombatPersistenceEnvelope.StartReceipt> starts = new HashMap<>();
        startReceipts.forEach((id, value) -> starts.put(id,
            new CombatPersistenceEnvelope.StartReceipt(value.owner(), value.encounterId())));
        return Map.copyOf(starts);
    }
}
