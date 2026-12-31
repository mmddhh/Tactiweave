package cc.sighs.dndturn.platform.server.projectile;

import static cc.sighs.dndturn.platform.server.damage.DamageResolution.*;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.platform.spatial.MinecraftCoordinates;
import cc.sighs.dndturn.platform.server.entity.MinecraftProjectiles;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

final class ItemCollisions {
    private OperationRecord.Snapshot waterImpact;
    boolean waterContact(net.minecraft.world.entity.projectile.Projectile potion, LivingEntity target) {
        var impact = waterImpact;
        if (impact == null || !impact.source().equals(potion.getUUID())
                || !(potion.getOwner() instanceof ServerPlayer owner) || !owner.getUUID().equals(impact.owner())) return false;
        var domain = impact.encounterId();
        var definition = coordinator.actorStates.content().mob(domain, target);
        if (definition == null || !domain.equals(coordinator.engine.encounterOf(target.getUUID()))) return false;
        var traits = definition.passives();
        boolean acid = traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.WATER_ACID);
        if (!acid && !traits.contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.WATER_COLD)) return false;
        var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.encounters(coordinator.server);
        var result = runtime.combat().damagePlan(coordinator.actorStates.context(owner), target.getUUID(),
                UUID.randomUUID(), impact.operationId(), acid
                ? cc.sighs.dndturn.platform.server.action.ArrowConditions.WATER_ACID
                : cc.sighs.dndturn.platform.server.action.ArrowConditions.WATER_COLD, false);
        if (acid && result.outcome() == OperationRecord.Outcome.COMPLETED && target.isAlive())
            cc.sighs.dndturn.platform.server.damage.DamageReceivers.server().find(target)
                    .waterResponse(coordinator.actorStates.context(target), coordinator.engine.stateView(domain));
        return true;
    }

    private final ProjectileExecutionCoordinator coordinator;

    ItemCollisions(ProjectileExecutionCoordinator owner) { this.coordinator = owner; }

    net.minecraft.world.entity.projectile.ProjectileDeflection itemProjectileImpact(
        net.minecraft.world.entity.projectile.Projectile projectile,HitResult hit,
        java.util.function.Supplier<net.minecraft.world.entity.projectile.ProjectileDeflection> original) {
        if (!MinecraftProjectiles.supported(projectile) || !coordinator.projectileSources.projectileOrigins.containsKey(projectile.getUUID())) return original.get();
        var none=net.minecraft.world.entity.projectile.ProjectileDeflection.NONE;
        if (coordinator.projectileQuarantine.quarantinedProjectiles.containsKey(projectile.getUUID())) return none;
        UUID domain=coordinator.projectileDomains.liveProjectileDomain(projectile.getUUID());
        if (domain==null) return original.get();
        if (!domain.equals(coordinator.environment.domain(projectile.level()))) return none;
        var origin=coordinator.projectileSources.projectileOrigins.get(projectile.getUUID());
        UUID target=hit instanceof EntityHitResult eh?eh.getEntity().getUUID():null;
        UUID operation=ArrowCollisions.arrowOperationId(projectile.getUUID(),target);
        if (coordinator.engine.resultFor(domain,operation)!=null) return none;
        var owner=coordinator.server.getPlayerList().getPlayer(origin.ownerId());
        boolean admitted=false;
        coordinator.host.enterOutcome();
        try {
            if (owner==null || owner.level()!=projectile.level()) throw new IllegalStateException("item effect owner unavailable");
            double radius=projectile instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion?4.5:2;
            var contact=hit.getLocation();
            for (var pos:BlockPos.betweenClosed(BlockPos.containing(contact.x-radius,contact.y-2,contact.z-radius),
                BlockPos.containing(contact.x+radius,contact.y+3,contact.z+radius))) {
                if (!projectile.level().hasChunkAt(pos) || !domain.equals(coordinator.host.encounterAtBlock((ServerLevel)projectile.level(),pos))
                    || !projectile.level().mayInteract(owner,pos) || coordinator.server.isUnderSpawnProtection((ServerLevel)projectile.level(),pos,owner))
                    throw new IllegalStateException("item impact footprint outside permitted loaded domain");
            }
            if (hit instanceof net.minecraft.world.phys.BlockHitResult bh
                && !MinecraftProjectiles.inert(projectile.level().getBlockState(bh.getBlockPos())))
                throw new IllegalStateException("projectile block callback requires an adapter");
            if (target!=null && !(projectile.level().getEntity(target) instanceof LivingEntity)
                && !(projectile instanceof net.minecraft.world.entity.projectile.FishingHook
                    && projectile.level().getEntity(target) instanceof net.minecraft.world.entity.item.ItemEntity))
                throw new IllegalStateException("projectile deflection target unsupported");
            var affected=projectile.level().getEntitiesOfClass(LivingEntity.class,
                projectile.getBoundingBox().move(contact.subtract(projectile.position())).inflate(radius,2,radius));
            if (affected.size()>32) throw new IllegalStateException("potion target budget exceeded");
            for (var body:affected) if (projectile instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion
                && (!domain.equals(coordinator.engine.encounterOf(body.getUUID())) || body instanceof ServerPlayer && body!=owner))
                throw new IllegalStateException("potion area includes an unauthorized target");
            var snapshot=new OperationRecord.Snapshot(operation,origin.rootOperationId(),domain,origin.ownerId(),projectile.getUUID(),target,
                coordinator.host.clock(),coordinator.engine.stateView(domain).version(),MinecraftCoordinates.cell(projectile.blockPosition()),MinecraftCoordinates.cell(BlockPos.containing(contact)),
                OperationRecord.Kind.ENVIRONMENT,coordinator.generation);
            if (!coordinator.engine.beginCausalItemImpact(origin,snapshot)) throw new IllegalStateException("causal item effect admission denied");
            admitted=true;
            net.minecraft.world.entity.projectile.ProjectileDeflection result;
            int cursor = coordinator.engine.resultCursor(domain);
            try (var applications=coordinator.host.applications(() -> snapshot,affected)) {
                var previous = waterImpact;
                waterImpact = snapshot;
                try { result = original.get(); }
                finally { waterImpact = previous; }
            }
            var observed = coordinator.engine.childOutcome(snapshot, cursor, OperationRecord.Outcome.COMPLETED);
            coordinator.engine.publish(domain,operation,0,observed.outcome(),"native item impact completed",0,observed.damage(),true);
            return result;
        } catch(RuntimeException failure) {
            if (admitted && coordinator.engine.pendingOperation(domain,operation)!=null)
                coordinator.engine.publish(domain,operation,0,OperationRecord.Outcome.UNKNOWN,"item impact outcome uncertain",0,0,true);
            else if (!admitted) coordinator.engine.rejectCausalProjectileEffect(domain,operation,origin.ownerId(),projectile.getUUID(),target,coordinator.host.clock(),failure.getMessage());
            coordinator.projectileQuarantine.quarantineProjectile(projectile.getUUID(),domain,target,"item impact requires reconciliation: "+failure.getMessage());
            return none;
        } finally {
            coordinator.host.exitOutcome();
            coordinator.host.flushOutcome();
        }
    }

    boolean handleSnowballImpact(net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball ball, HitResult hit) {
        var origin = coordinator.projectileSources.projectileOrigins.get(ball.getUUID());
        UUID domain = coordinator.projectileDomains.liveProjectileDomain(ball.getUUID());
        if (origin == null || domain == null) return coordinator.host.isEntityInsidePausedRegion(ball);
        if (!domain.equals(coordinator.environment.domain(ball.level()))) return true;
        UUID target = hit instanceof EntityHitResult entityHit ? entityHit.getEntity().getUUID() : null;
        UUID operation = ArrowCollisions.arrowOperationId(ball.getUUID(), target);
        if (coordinator.engine.resultFor(domain, operation) != null) { ball.discard(); return true; }
        var state = coordinator.engine.stateView(domain);
        var selected = origin.launchTrace();
        Entity contacted = target == null ? null : ball.level().getEntity(target);
        if (target == null) {
            coordinator.engine.recordCausalProjectileContact(domain, operation, origin.ownerId(), ball.getUUID(), null,
                coordinator.host.clock(), OperationRecord.Outcome.COMPLETED, "snowball hit block");
        } else if (selected == null || !selected.targetId().equals(target)
            || !(contacted instanceof LivingEntity)
            || !domain.equals(coordinator.engine.encounterOf(target))) {
            coordinator.engine.rejectCausalProjectileEffect(domain, operation, origin.ownerId(), ball.getUUID(), target,
                coordinator.host.clock(), "snowball contact outside selected supported target");
        } else {
            var snapshot = coordinator.host.operationSnapshot(operation, null, domain, origin.ownerId(), ball.getUUID(), target,
                coordinator.host.clock(), state.version(), null, null, OperationRecord.Kind.ATTACK);
            if (!coordinator.engine.beginCausalProjectileAttack(origin, snapshot)) return true;
            var receiver = coordinator.actorStates.content().mob(domain, (LivingEntity)contacted);
            if (selected.hit() && receiver != null && receiver.passives().contains(
                    cc.sighs.dndturn.domain.mob.MobDefinition.Trait.WATER_COLD)
                    && ball.getOwner() instanceof ServerPlayer owner && owner.getUUID().equals(origin.ownerId())) {
                coordinator.host.enterOutcome();
                try {
                    var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.encounters(coordinator.server);
                    var child = runtime.combat().damagePlan(coordinator.actorStates.context(owner), target,
                            UUID.randomUUID(), operation, cc.sighs.dndturn.platform.server.action.ArrowConditions.WATER_COLD, false);
                    var evidence = child.damageTrace();
                    var trace = evidence == null ? null : new DamageTrace(operation, target, selected.rollMode(),
                            selected.firstDie(), selected.secondDie(), selected.selectedDie(), selected.rollTotal(),
                            selected.targetArmorClass(), true, selected.critical(), evidence.weaponDamage(),
                            evidence.toughnessReduction(), evidence.tacticalDamage(), evidence.vanillaAccepted(),
                            evidence.absorptionLoss(), evidence.healthLoss(), evidence.evidence());
                    coordinator.engine.publish(domain, operation, 0, child.outcome(), "snowball cold contact",
                            0, child.actualDamage(), true, trace);
                    ball.discard();
                    coordinator.host.sync(coordinator.engine.stateView(domain));
                } catch (RuntimeException error) {
                    if (coordinator.engine.pendingOperation(domain, operation) != null)
                        coordinator.engine.publish(domain, operation, 0, OperationRecord.Outcome.UNKNOWN,
                                "uncertain snowball contact", 0, 0, true);
                    coordinator.quarantineProjectile(ball.getUUID(), domain, target, "snowball contact requires reconciliation");
                } finally {
                    coordinator.host.exitOutcome();
                    coordinator.host.flushOutcome();
                }
                return true;
            }
            var trace = new DamageTrace(operation, target, selected.rollMode(), selected.firstDie(), selected.secondDie(),
                selected.selectedDie(), selected.rollTotal(), selected.targetArmorClass(), selected.hit(), selected.critical(),
                0, selected.toughnessReduction(), 0, false, 0, 0,
                coordinator.arrowCollisions.damageEvidence(ball, state, selected.hit() ? DamageTrace.Stage.ZERO_DAMAGE : DamageTrace.Stage.MISS, null, List.of()));
            coordinator.engine.publish(domain, operation, 0, OperationRecord.Outcome.COMPLETED,
                selected.hit() ? "snowball hit: vanilla base damage is zero for supported target" : "snowball missed",
                0, 0, true, trace);
        }
        ball.discard();
        coordinator.host.sync(coordinator.engine.stateView(domain));
        return true;
    }
}
