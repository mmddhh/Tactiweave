package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.domain.ability.AbilityDefinition;
import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.fact.ResourceKey;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.action.MinecraftAbilityAdapter;
import cc.sighs.dndturn.platform.server.damage.TacticalDamageContext;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.platform.server.persistence.CombatPersistenceEnvelope;
import cc.sighs.dndturn.platform.server.projectile.ProjectileExecutionCoordinator;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.projectile.*;
import net.minecraft.world.entity.projectile.hurtingprojectile.*;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;

public abstract class MonsterProjectiles extends MinecraftAbilityAdapter implements ProjectileExecutionCoordinator.MobImpact {
    protected MonsterProjectiles(AbilityDefinition definition) { super(definition); }
    static final String BLUE = "dndturn:blue_skull";

    static void damage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof WitherBoss boss) || !(boss.level() instanceof ServerLevel level)
                || event.getInflictedDamage() <= 0 || event.getSource().getEntity() != null
                && !event.getSource().is(net.minecraft.world.damagesource.DamageTypes.LIGHTNING_BOLT)
                && !TacticalDamageContext.appliedType(event, DamageType.LIGHTNING)) return;
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        if (runtime == null || runtime.encounterOf(boss.getUUID()) == null || level.getEntity(boss.getUUID()) != boss) return;
        var actor = runtime.actorStates().context(boss);
        if (!blueReady(actor)) blue(actor, 1);
    }

    static boolean blueReady(LiveActorContext actor) {
        return actor.state().persistent().resources().getOrDefault(BLUE, 0.0) == 1;
    }

    private static void blue(LiveActorContext actor, int delta) {
        var state = actor.state();
        ServerRuntime.encounters(actor.level().getServer()).actorStates().command(actor,
                new ActorStates.Command(UUID.randomUUID(), actor.id(), state.revision(), List.of(
                        new ActorStates.Resource(new ResourceKey(BLUE), delta, !state.persistent().resources().containsKey(BLUE)))));
    }

    static boolean projectile(MobAction action) {
        return switch (action.id()) {
            case "trident", "wind_charge", "fireball_volley", "wither_head", "blue_wither_head", "bullet", "potion", "fireball" -> true;
            default -> false;
        };
    }

    protected static String launch(ActionExecutionCoordinator actions, LiveActorContext actor,
            ActionExecutionCoordinator.Execution execution, LivingEntity selected, MobAction action) {
        var level = actor.level();
        var runtime = ServerRuntime.encounters(level.getServer());
        var domain = execution.snapshot().encounterId();
        var targets = new ArrayList<LivingEntity>();
        targets.add(selected);
        boolean skull = action.id().endsWith("wither_head");
        if (skull || action.id().equals("fireball_volley")) {
            for (var id : runtime.state(domain).order()) {
                if (targets.size() == 3) break;
                if (level.getEntity(id) instanceof LivingEntity candidate && candidate != selected
                        && actions.legalDamageTarget(execution, candidate, false)
                        && actor.body().canAttack(candidate) && actor.body().hasLineOfSight(candidate)
                        && AttackGeometry.aim(actor.body(), actor.body().position(), candidate, action).reaches(candidate))
                    targets.add(candidate);
            }
        }
        int count = 0;
        for (int head = 0; head < targets.size(); head++) {
            var target = targets.get(head);
            actor.verifyCurrent();
            if (!actions.legalDamageTarget(execution, target, false) || !actor.body().hasLineOfSight(target)) continue;
            var body = actor.body();
            var from = body.getEyePosition();
            if (head > 0 && skull) {
                double angle = Math.toRadians(body.getYRot() + 180 * (head - 1));
                from = from.add(Math.cos(angle) * 1.3, -.55, Math.sin(angle) * 1.3);
            }
            var delta = target.getBoundingBox().getCenter().subtract(from);
            var direction = delta.normalize();
            boolean blue = head == 0 && action.id().equals("blue_wither_head");
            var defense = runtime.actorStates().content().mob(domain, target);
            boolean harm = action.id().equals("potion") && defense != null
                    && defense.immunities().contains(DamageType.POISON);
            Projectile shot = switch (action.id()) {
                case "trident" -> {
                    var stack = body.getMainHandItem();
                    if (!stack.is(Items.TRIDENT)) throw new IllegalStateException("trident unequipped");
                    yield new net.minecraft.world.entity.projectile.arrow.ThrownTrident(level, body, stack);
                }
                case "wind_charge" -> new net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.BreezeWindCharge(
                        (net.minecraft.world.entity.monster.breeze.Breeze)body, level);
                case "fireball" -> new LargeFireball(level, body, direction, 1);
                case "fireball_volley" -> new SmallFireball(level, body, direction);
                case "bullet" -> new ShulkerBullet(level, body, target, Direction.Axis.Y);
                case "potion" -> new ThrownSplashPotion(level, body, PotionContents.createItemStack(Items.SPLASH_POTION, harm ? Potions.HARMING : Potions.POISON));
                case "wither_head", "blue_wither_head" -> {
                    var result = new WitherSkull(level, body, direction);
                    result.setDangerous(blue);
                    yield result;
                }
                default -> throw new IllegalArgumentException("unsupported projectile");
            };
            if (!(shot instanceof ShulkerBullet)) {
                shot.setPos(from);
                // Keep an incoming arrow from contacting the Ghast before its outgoing fireball.
                if (shot instanceof LargeFireball && delta.length() >= 5) {
                    var offset = direction.scale(2.8);
                    var swept = shot.getBoundingBox().expandTowards(offset);
                    if (level.hasChunksAt(net.minecraft.core.BlockPos.containing(swept.minX, swept.minY, swept.minZ),
                            net.minecraft.core.BlockPos.containing(swept.maxX, swept.maxY, swept.maxZ))
                            && level.getWorldBorder().isWithinBounds(swept) && level.noCollision(shot, swept))
                        shot.setPos(from.add(offset));
                }
                if (shot instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident)
                    shot.shoot(delta.x, delta.y + delta.horizontalDistance() * .2, delta.z, 1.6F,
                            14 - level.getDifficulty().getId() * 4);
                else if (shot instanceof ThrownSplashPotion)
                    shot.shoot(delta.x, delta.y + delta.horizontalDistance() * .2, delta.z, .8F, 0);
                else shot.setDeltaMovement(direction.scale(.65));
            }
            if (runtime.projectiles().launch(actor, execution, target, shot, harm ? "harming" : skull && !blue ? "wither_head" : action.id())) {
                count++;
                if (blue) blue(actor, -1);
            }
        }
        if (count < targets.size()) execution.recordOutcome(OperationRecord.Outcome.PARTIAL);
        return "action=" + action.id() + " launched=" + count;
    }

    private static void healOnKill(LiveActorContext actor, LivingEntity victim, OperationRecord.Result result) {
        if (actor.body() instanceof WitherBoss boss && boss.isAlive() && victim.isDeadOrDying()
                && result.actualDamage() > 0 && result.damageTrace() != null && result.damageTrace().vanillaAccepted())
            boss.heal(5);
    }

    /** Keep block callbacks on the original projectile, with tactical entity effects settled separately. */
    private static String blockImpact(LiveActorContext actor, Projectile projectile, HitResult hit,
                                      cc.sighs.dndturn.domain.encounter.StateView state) {
        boolean wind = projectile instanceof net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.BreezeWindCharge;
        boolean ball = projectile instanceof LargeFireball;
        boolean small = projectile instanceof SmallFireball;
        if (!wind && !ball && !small && !(projectile instanceof WitherSkull)) return "";
        var level = actor.level();
        var point = hit.getLocation();
        var center = net.minecraft.core.BlockPos.containing(point);
        int radius = wind ? 7 : 3;
        var low = center.offset(-radius, -radius, -radius);
        var high = center.offset(radius, radius, radius);
        if (!level.hasChunksAt(low, high) || !level.getWorldBorder().isWithinBounds(low)
                || !level.getWorldBorder().isWithinBounds(high)) return " blocks=outside";
        var spawn = level.getRespawnData();
        int protection = level.getServer() instanceof net.minecraft.server.dedicated.DedicatedServer server
                && !server.getPlayerList().getOps().isEmpty() && spawn.dimension() == level.dimension()
                ? server.spawnProtectionRadius() : 0;
        if (protection > 0 && Math.max(Math.abs(center.getX() - spawn.pos().getX()),
                Math.abs(center.getZ() - spawn.pos().getZ())) <= protection + radius) return " blocks=protected";
        var before = new HashMap<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState>();
        for (var pos : net.minecraft.core.BlockPos.betweenClosed(low, high)) {
            if (!state.region().containsPoint(pos.getX()+.5, pos.getY()+.5, pos.getZ()+.5)) return " blocks=outside";
            if (!level.isOutsideBuildHeight(pos)) before.put(pos.immutable(), level.getBlockState(pos));
        }
        boolean grief = net.neoforged.neoforge.event.EventHooks.canEntityGrief(level, actor.body());
        if (small) {
            if (!grief || !(hit instanceof net.minecraft.world.phys.BlockHitResult block)) return "";
            var pos = block.getBlockPos().relative(block.getDirection());
            if (!level.isOutsideBuildHeight(pos) && level.isEmptyBlock(pos)
                    && net.minecraft.world.level.block.BaseFireBlock.canBePlacedAt(level, pos, block.getDirection())) {
                var fire = net.minecraft.world.level.block.BaseFireBlock.getState(level, pos);
                level.setBlockAndUpdate(pos, fire);
            }
        } else if (wind) {
            var trigger = new net.minecraft.world.level.SimpleExplosionDamageCalculator(true, false, Optional.of(0F),
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.tags.BlockTags.BLOCKS_WIND_CHARGE_EXPLOSIONS)
                            .map(java.util.function.Function.identity()));
            level.explode(projectile, null, trigger, point.x, point.y, point.z, 3, false,
                    net.minecraft.world.level.Level.ExplosionInteraction.TRIGGER,
                    net.minecraft.core.particles.ParticleTypes.GUST_EMITTER_SMALL,
                    net.minecraft.core.particles.ParticleTypes.GUST_EMITTER_LARGE,
                    net.minecraft.util.random.WeightedList.of(), net.minecraft.sounds.SoundEvents.BREEZE_WIND_CHARGE_BURST);
        } else {
            var blast = new net.minecraft.world.level.SimpleExplosionDamageCalculator(grief, false, Optional.of(0F), Optional.empty());
            level.explode(projectile, null, blast, point.x, point.y, point.z, 1, ball && grief,
                    net.minecraft.world.level.Level.ExplosionInteraction.MOB,
                    net.minecraft.core.particles.ParticleTypes.EXPLOSION, net.minecraft.core.particles.ParticleTypes.EXPLOSION_EMITTER,
                    net.minecraft.util.random.WeightedList.of(), net.minecraft.sounds.SoundEvents.GENERIC_EXPLODE);
        }
        int changed = 0, fires = 0;
        for (var entry : before.entrySet()) {
            var after = level.getBlockState(entry.getKey());
            if (after != entry.getValue()) {
                changed++;
                if (after.is(net.minecraft.tags.BlockTags.FIRE)) fires++;
            }
        }
        return " blocks=" + changed + " fires=" + fires;
    }

    @Override public String impact(LiveActorContext actor, OperationRecord.Snapshot contact, Projectile projectile,
                                 HitResult hit, CombatPersistenceEnvelope.MobShot shot, int roundTicks) {
        var runtime = ServerRuntime.encounters(actor.level().getServer());
        var state = runtime.state(contact.encounterId());
        var actions = ContentMobActions.contentDefinition(actor).actions();
        boolean reflected = shot.deflection() != null;
        var source = reflected ? runtime.actorStates().context((LivingEntity)projectile.getOwner()) : actor;
        var intended = reflected ? actor.id() : shot.target();
        var continuity = reflected ? shot.ownerContinuity() : shot.targetContinuity();
        boolean harming = shot.action().equals("harming");
        String actionId = harming ? "potion" : shot.action();
        var direct = actions.stream().filter(a -> a.id().equals(actionId)).findFirst().orElseThrow();
        var content = runtime.actorStates().content();
        if (hit instanceof EntityHitResult collision && collision.getEntity() instanceof LivingEntity victim
                && victim.isAlive() && victim.getUUID().equals(intended)
                && content.bound(state.id(), new LiveActorContext(victim), continuity)
                && source.requireFacts().hostile(state.id(), source.id(), victim.getUUID())
                && direct.kind() == MobAction.Kind.ATTACK) {
            if (projectile instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident spear) {
                var nativeSource = actor.level().damageSources().trident(spear, actor.body());
                float power = net.minecraft.world.item.enchantment.EnchantmentHelper.modifyDamage(
                        actor.level(), spear.getWeaponItem(), victim, nativeSource, direct.damage().getFirst().flatBonus());
                var part = new cc.sighs.dndturn.domain.mob.DamageComponent(0, 0, Math.round(power), DamageType.PIERCING);
                direct = new MobAction(direct.id(), direct.kind(), direct.attackBonus(), 0, direct.range(), direct.longRange(),
                        List.of(part), null, 0, false, null, 0, 0, 0, null, 0, spear.getWeaponItem().isEnchanted(),
                        0, direct.shape(), false, List.of(), direct.activation());
            }
            var result = runtime.combat().damagePlan(source, victim.getUUID(), UUID.randomUUID(), contact.operationId(), direct, false);
            healOnKill(actor, victim, result);
            var trace = result.damageTrace();
            if (trace != null && trace.hit() && trace.vanillaAccepted() && victim.isAlive() && shot.action().equals("wind_charge")) {
                var delta = actor.body().position().subtract(victim.position());
                var before = victim.getDeltaMovement();
                victim.knockback(1.0, delta.x, delta.z);
                if (!before.equals(victim.getDeltaMovement()))
                    runtime.movement().noteKnockbackImpulse(victim, result.snapshot().operationId());
            }
            if (trace != null && trace.hit() && trace.vanillaAccepted() && victim.isAlive()
                    && "levitating".equals(direct.condition())) {
                var definition = content.mob(state.id(), victim);
                if (definition == null || !definition.conditionImmunities().contains(direct.condition()))
                    victim.addEffect(new MobEffectInstance(MobEffects.LEVITATION, roundTicks * direct.durationRounds()));
            }
        }
        String burst = switch (actionId) {
            case "fireball" -> "burst";
            case "wither_head" -> "wither_burst";
            case "blue_wither_head" -> "blue_burst";
            case "potion" -> "potion";
            default -> null;
        };
        if (burst == null) return blockImpact(actor, projectile, hit, state);
        var area = actions.stream().filter(a -> a.id().equals(burst)).findFirst().orElseThrow();
        if (harming) {
            var parts = area.damage().stream().map(part -> new cc.sighs.dndturn.domain.mob.DamageComponent(
                    part.dice(), part.sides(), part.flatBonus(), DamageType.NECROTIC)).toList();
            area = new MobAction("harming", area.kind(), area.attackBonus(), area.reach(), area.range(), area.longRange(),
                    parts, area.saveAbility(), area.saveDc(), area.halfOnSave(), null, 0, area.radius(),
                    0, null, 0, true, area.saveFrom(), area.shape(), area.creatures(), List.of(), MobAction.Activation.FOLLOW_UP);
        }
        var point = hit.getLocation();
        var geometry = new AttackGeometry(area, point, point, projectile.getBoundingBox());
        int count = 0;
        for (var id : state.order()) {
            if (count >= 16) break;
            if (id.equals(source.id()) || !(actor.level().getEntity(id) instanceof LivingEntity body) || !body.isAlive()
                    || reflected && body instanceof net.minecraft.server.level.ServerPlayer
                    || !area.creatures() && !actor.requireFacts().hostile(state.id(), actor.id(), id)
                    || !state.region().containsPoint(body.getX(), body.getY(), body.getZ())
                    || !geometry.hits(body, null)) continue;
            var result = runtime.combat().damagePlan(source, id, UUID.randomUUID(), contact.operationId(), area, false);
            healOnKill(actor, body, result);
            count++;
        }
        return blockImpact(actor, projectile, hit, state);
    }
}
