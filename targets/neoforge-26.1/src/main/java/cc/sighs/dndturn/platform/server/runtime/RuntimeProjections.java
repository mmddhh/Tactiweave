package cc.sighs.dndturn.platform.server.runtime;

import cc.sighs.dndturn.platform.observation.ItemStackFingerprint;
import cc.sighs.dndturn.platform.projection.PresentationUseIdentity;

import cc.sighs.dndturn.platform.projection.PresentationState;
import cc.sighs.dndturn.platform.server.control.ActorControlPolicy;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import cc.sighs.dndturn.platform.server.runtime.EncounterRuntime.*;

final class RuntimeProjections {
    private final EncounterRuntime coordinator;

    RuntimeProjections(EncounterRuntime owner) { this.coordinator = owner; }

    void flushResultPages() {
        coordinator.requireThread();
        coordinator.projections.flush();
    }

    void syncBodyStateTransitions() {
        coordinator.requireThread();
        coordinator.lifecycle.exitAuthorizations().reconcile(coordinator.engine, coordinator::resolve);
        Set<UUID> online = new HashSet<>();
        for (ServerPlayer player : coordinator.server.getPlayerList().getPlayers()) {
            online.add(player.getUUID());
            sendBodyState(player, MinecraftCombatRuntime.isBodyPaused(player),
                ActorControlPolicy.leasedMovement(AuthorityProjection.actor(player)).allowed());
        }
        coordinator.projections.retainOnline(online);
        coordinator.entityProjections.sync();
    }

    void sendBodyState(ServerPlayer player, boolean paused, boolean movementAllowed) {
        coordinator.requireThread();
        if (coordinator.closing) return;
        coordinator.projections.body(player, paused, movementAllowed);
    }

    PresentationState.Facts presentationFacts(Entity entity) {
        coordinator.requireThread();
        UUID member = coordinator.engine.encounterOf(entity.getUUID());
        UUID controller = null;
        Vec3 center = entity.getBoundingBox().getCenter();
        for (var entry : coordinator.world.regions().entrySet()) {
            if (entry.getValue().dimension().equals(entity.level().dimension().identifier().toString())
                && entry.getValue().containsPoint(center.x, center.y, center.z) && !coordinator.exitedRegion(entity, entry.getKey())) {
                controller = entry.getKey(); break;
            }
        }
        var use = PresentationState.Use.STOPPED;
        if (controller != null && entity instanceof LivingEntity living && living.isUsingItem()) {
            UUID identity = coordinator.actions == null ? null : coordinator.actions.presentationUseId(entity.getUUID());
            if (identity == null) identity = ((PresentationUseIdentity)living).dndturn$useIdentity();
            if (identity != null) use = new PresentationState.Use(identity, living.getUsedItemHand(), ItemStackFingerprint.revision(living, living.getUseItem()),
                Math.max(0, living.getTicksUsingItem()), Math.max(0, living.getUseItemRemainingTicks()));
        }
        boolean paused = entity instanceof ServerPlayer player ? MinecraftCombatRuntime.isBodyPaused(player) : coordinator.world.clientEntityPaused(entity);
        return new PresentationState.Facts(member, controller,
            controller == null ? "RELEASED" : coordinator.engine.stateView(controller).phase().name(), paused, use,
            controller == null ? 0 : coordinator.engine.environmentTime(controller));
    }
}
