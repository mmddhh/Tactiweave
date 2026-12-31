package cc.sighs.dndturn.platform.server.projectile;

import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.operation.ProjectileOrigin;
import cc.sighs.dndturn.platform.diagnostics.DebugDiagnostics;
import cc.sighs.dndturn.platform.server.entity.MinecraftProjectiles;
import cc.sighs.dndturn.platform.server.action.TacticalLaunchContext;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;

final class ProjectileSources {
    private final ProjectileExecutionCoordinator coordinator;

    ProjectileSources(ProjectileExecutionCoordinator owner) { this.coordinator = owner; }

    final Map<UUID, CombatPersistenceEnvelope.ProjectileAbility> projectileAbilities = new HashMap<>();

    /** Value evidence survives departure of the owner; simulation domain is a scheduler projection. */
    final Map<UUID, ProjectileOrigin> projectileOrigins = new HashMap<>();

    final Set<UUID> retainedProjectileHistory = new HashSet<>();

    void captureArrowOrigin(AbstractArrow arrow, boolean loadedFromDisk) {
        coordinator.requireThread();
        if (loadedFromDisk || !(arrow.level() instanceof ServerLevel level)) return;
        Entity owner = arrow.getOwner();
        ItemStack weapon = arrow.getWeaponItem();
        String weaponId = weapon == null || weapon.isEmpty() ? ""
            : BuiltInRegistries.ITEM.getKey(weapon.getItem()).toString();
        ItemStack ammunition = arrow.getPickupItemStackOrigin();
        String ammoId = ammunition.isEmpty() ? ""
            : BuiltInRegistries.ITEM.getKey(ammunition.getItem()).toString();
        projectileOrigins.putIfAbsent(arrow.getUUID(), new ProjectileOrigin(arrow.getUUID(),
            owner == null ? null : owner.getUUID(), TacticalLaunchContext.current() == null ? null : TacticalLaunchContext.current().operation(),
            owner == null ? null : coordinator.engine.encounterOf(owner.getUUID()),
            level.dimension().identifier().toString(), coordinator.host.clock(),
            MinecraftProjectiles.arrowBaseDamage(arrow), weaponId, ammoId,
            owner instanceof ServerPlayer, true,
            weapon != null && weapon.getOrDefault(DataComponents.ENCHANTMENTS,
                net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY).size() > 0,
            TacticalLaunchContext.current() == null ? null : TacticalLaunchContext.current().trace()));
        if (TacticalLaunchContext.current() != null) {
            var launch = TacticalLaunchContext.current();
            if (owner == null || !launch.owner().equals(owner.getUUID())) throw new IllegalStateException("launch owner mismatch");
            TacticalLaunchContext.observe(arrow);
            if (launch.invocation() != null) projectileAbilities.put(arrow.getUUID(),
                new CombatPersistenceEnvelope.ProjectileAbility(launch.root(), launch.invocation(), null));
            coordinator.projectileDomains.projectileSimulationDomains.put(arrow.getUUID(), TacticalLaunchContext.current().encounter());
            retainedProjectileHistory.add(arrow.getUUID());
        }
        coordinator.persistence.changed();
    }

    void captureSnowballOrigin(net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball ball, boolean loaded) {
        var launch = TacticalLaunchContext.current();
        if (loaded || launch == null || ball.getOwner() == null || !launch.owner().equals(ball.getOwner().getUUID())) return;
        projectileOrigins.put(ball.getUUID(), new ProjectileOrigin(ball.getUUID(), launch.owner(), launch.operation(), launch.encounter(),
            ball.level().dimension().identifier().toString(), coordinator.host.clock(), 0, "minecraft:snowball", "minecraft:snowball", true, true, false, launch.trace()));
        if (launch.invocation() != null) projectileAbilities.put(ball.getUUID(),
            new CombatPersistenceEnvelope.ProjectileAbility(launch.root(), launch.invocation(), null));
        coordinator.projectileDomains.projectileSimulationDomains.put(ball.getUUID(), launch.encounter());
        retainedProjectileHistory.add(ball.getUUID());
        coordinator.persistence.changed();
    }

    void captureItemProjectile(net.minecraft.world.entity.projectile.Projectile projectile, boolean loaded) {
        var launch=TacticalLaunchContext.current();
        if (loaded || launch==null || !MinecraftProjectiles.matches(projectile,launch.invocation())
            || projectile.getOwner()==null || !launch.owner().equals(projectile.getOwner().getUUID())) return;
        String item=projectile instanceof net.minecraft.world.entity.projectile.FishingHook ? "minecraft:fishing_rod"
            : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(
                ((net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile)projectile).getItem().getItem()).toString();
        projectileOrigins.put(projectile.getUUID(),new ProjectileOrigin(projectile.getUUID(),launch.owner(),launch.operation(),launch.encounter(),
            projectile.level().dimension().identifier().toString(),coordinator.host.clock(),0,item,item,true,true,false,null));
        projectileAbilities.put(projectile.getUUID(),new CombatPersistenceEnvelope.ProjectileAbility(launch.root(),launch.invocation(), null));
        coordinator.projectileDomains.projectileSimulationDomains.put(projectile.getUUID(),launch.encounter()); retainedProjectileHistory.add(projectile.getUUID());
        coordinator.persistence.changed();
    }

    boolean ownsItemProjectile(ServerPlayer player,net.minecraft.world.entity.projectile.Projectile projectile) {
        var origin=projectileOrigins.get(projectile.getUUID());
        return origin!=null && origin.launchVerified() && player.getUUID().equals(origin.ownerId())
            && projectileAbilities.containsKey(projectile.getUUID()) && !coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(projectile.getUUID());
    }

    ProjectileOrigin origin(UUID id) { return projectileOrigins.get(id); }

    Map<UUID, ProjectileOrigin> origins() { return Map.copyOf(projectileOrigins); }

    Map<UUID, CombatPersistenceEnvelope.ProjectileAbility> abilities() { return Map.copyOf(projectileAbilities); }

    void expireOrigins(long retention) {
        int before = projectileOrigins.size();
        for (UUID projectileId : List.copyOf(projectileOrigins.keySet())) {
            ProjectileOrigin origin = projectileOrigins.get(projectileId);
            if (origin == null || coordinator.host.clock() - origin.launchedServerTick() < retention) continue;
            // A live or still-relevant projectile keeps its launch evidence.
            if (coordinator.host.resolve(projectileId) != null
                || coordinator.projectileRecovery.pendingProjectileAttacks.containsKey(projectileId)
                || projectileAbilities.containsKey(projectileId)
                || coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(projectileId)) continue;
            projectileOrigins.remove(projectileId);
            coordinator.projectileDomains.projectileSimulationDomains.remove(projectileId);
            retainedProjectileHistory.remove(projectileId);
        }
        if (projectileOrigins.size() != before) {
            DebugDiagnostics.log("PROJECTILE_HISTORY_EXPIRED", () -> "removed=" + (before - projectileOrigins.size()));
            coordinator.persistence.changed();
        }
    }
}
