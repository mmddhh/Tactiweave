package cc.sighs.dndturn.platform.server.encounter;

import cc.sighs.dndturn.platform.server.entity.MinecraftDeaths;
import cc.sighs.dndturn.platform.projection.PresentationIdentity;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

final class MemberDeaths {
    private final EncounterLifecycleCoordinator coordinator;

    MemberDeaths(EncounterLifecycleCoordinator owner) { this.coordinator = owner; }

    final Set<UUID> pendingDeaths = new HashSet<>();

    final Map<UUID, UUID> completedPlayerDeaths = new HashMap<>();

    void noteDeath(UUID entityId) {
        coordinator.requireThread();
        pendingDeaths.add(entityId);
    }

    void noteCompletedPlayerDeath(ServerPlayer player) {
        coordinator.requireThread();
        completedPlayerDeaths.put(player.getUUID(), ((PresentationIdentity) player).dndturn$presentationInstance());
        pendingDeaths.add(player.getUUID());
    }

    void confirmPendingDeaths() {
        coordinator.requireThread();
        if (coordinator.worldOutcomeDepth != 0) return;
        for (UUID entityId : Set.copyOf(pendingDeaths)) {
            pendingDeaths.remove(entityId);
            UUID completedInstance = completedPlayerDeaths.remove(entityId);
            Entity entity = coordinator.resolve(entityId);
            if (entity instanceof LivingEntity living
                && (cc.sighs.dndturn.platform.server.entity.MinecraftDeaths.deathCommitted(living)
                    || living instanceof ServerPlayer && !living.isAlive()
                        && ((PresentationIdentity) living).dndturn$presentationInstance().equals(completedInstance))) {
                coordinator.actorStates.death(entityId);
                coordinator.encounterDepartures.leave(entityId);
            }
        }
    }
}
