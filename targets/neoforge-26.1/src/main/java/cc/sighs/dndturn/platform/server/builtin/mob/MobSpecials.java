package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.domain.encounter.StateView;
import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.domain.actor.ActorStates;
import cc.sighs.dndturn.domain.effect.EffectDefinition;
import cc.sighs.dndturn.domain.effect.EffectInstance;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import cc.sighs.dndturn.platform.server.action.ActionExecutionCoordinator;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import cc.sighs.dndturn.platform.mixin.server.control.ShulkerAccess;
import cc.sighs.dndturn.platform.server.entity.BodyDistance;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.illager.Illusioner;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;

public final class MobSpecials {
    private MobSpecials() {}
    static final EffectDefinition MIRROR_COOLDOWN = spell("mirror_cooldown", EffectDefinition.Clock.TURN_START);
    static final EffectDefinition BLIND_COOLDOWN = spell("blind_cooldown", EffectDefinition.Clock.TURN_START);
    static final EffectDefinition LAST_BLIND = spell("last_blind", EffectDefinition.Clock.EXPLICIT);

    private static EffectDefinition spell(String name, EffectDefinition.Clock clock) {
        return new EffectDefinition("dndturn:" + name, 1, clock, EffectDefinition.Stacking.REPLACE, 1, false, true,
                List.of(), List.of(), Set.of(), EffectDefinition.InstancePolicy.SINGLE_PER_TARGET,
                EffectDefinition.Overflow.REJECT, EffectDefinition.Refresh.REPLACE);
    }

    private static final String FANG = "dndturn:resolved_fangs";

    static void preventSecondBite(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent event) {
        if (event.getSource().getDirectEntity() instanceof net.minecraft.world.entity.projectile.EvokerFangs fangs
                && fangs.getPersistentData().getBooleanOr(FANG, false)) event.setCanceled(true);
    }

    static boolean fangs(LiveActorContext actor, AttackGeometry geometry, StateView state) {
        var level = actor.level();
        var axis = geometry.point().subtract(geometry.origin()).multiply(1, 0, 1).normalize();
        var yaw = (float)Math.atan2(axis.z, axis.x);
        int spawned = 0;
        for (double offset = .5; offset <= Math.min(16, geometry.action().range()); offset += .75) {
            var point = actor.body().position().add(axis.scale(offset));
            var block = BlockPos.containing(point);
            if (!level.hasChunksAt(block.offset(-1, -1, -1), block.offset(1, 2, 1))
                    || !state.region().containsPoint(point.x, point.y, point.z)
                    || !level.getWorldBorder().isWithinBounds(block)
                    || !level.loadedAndEntityCanStandOnFace(block.below(), actor.body(), Direction.UP)
                    || !level.getBlockState(block).getCollisionShape(level, block).isEmpty()) continue;
            var fangs = new net.minecraft.world.entity.projectile.EvokerFangs(
                    level, point.x, point.y, point.z, yaw, spawned, actor.body());
            fangs.getPersistentData().putBoolean(FANG, true);
            if (level.addFreshEntity(fangs) && level.getEntity(fangs.getUUID()) == fangs) spawned++;
        }
        return spawned > 0;
    }

    static void converted(net.neoforged.neoforge.event.entity.living.LivingConversionEvent.Post event) {
        if (!(event.getEntity() instanceof net.minecraft.world.entity.npc.villager.Villager victim)
                || !(event.getOutcome() instanceof net.minecraft.world.entity.monster.zombie.ZombieVillager)
                || !(cc.sighs.dndturn.platform.server.damage.TacticalDamageContext.currentAttacker(victim)
                    instanceof net.minecraft.world.entity.monster.zombie.Zombie attacker)
                || !(attacker.level() instanceof net.minecraft.server.level.ServerLevel level)
                || level.getEntity(attacker.getUUID()) != attacker || !attacker.isAlive()) return;
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        if (runtime == null) return;
        var encounter = runtime.encounterOf(attacker.getUUID());
        if (encounter == null) return;
        var definition = runtime.actorStates().content().configuredMob(encounter, attacker);
        if (definition != null && definition.passives().contains(MobDefinition.Trait.INFECTION))
            attacker.heal(attacker.getMaxHealth() - attacker.getHealth());
    }

    static void gore(LiveActorContext actor, LivingEntity target, ActionExecutionCoordinator.Execution execution,
                     MobDefinition definition) {
        var level = actor.level();
        var runtime = ServerRuntime.encounters(level.getServer());
        var state = runtime.state(execution.snapshot().encounterId());
        boolean charge = definition.passives().contains(MobDefinition.Trait.CHARGE);
        if (charge) {
            var current = actor.state();
            var key = new cc.sighs.dndturn.domain.fact.ResourceKey(MobDefinition.CHARGE_USED);
            if (!execution.advancedToward(target, 3) || current.persistent().resources().getOrDefault(key.id(), 0.0) > 0) return;
            runtime.actorStates().command(actor, new ActorStates.Command(java.util.UUID.randomUUID(), actor.id(),
                    current.revision(), java.util.List.of(new ActorStates.Resource(key, 1,
                    !current.persistent().resources().containsKey(key.id()))), execution.actionOperation()));
            if (cc.sighs.dndturn.platform.server.character.SaveService.roll(target,
                    cc.sighs.dndturn.domain.character.Ability.STR, 14, "charge",
                    new java.util.Random(actor.body().getRandom().nextLong())).success()) return;
        } else if (!definition.passives().contains(MobDefinition.Trait.TUSKS)) return;
        var direction = target.position().subtract(actor.body().position()).multiply(1, 0, 1).normalize();
        for (int i = 0; i < (charge ? 8 : 4); i++) {
            var step = direction.scale(.25);
            var end = target.position().add(step);
            var box = target.getBoundingBox().expandTowards(step);
            if (level.getEntity(target.getUUID()) != target || !target.isAlive()
                    || !state.region().containsPoint(end.x, end.y, end.z) || !level.getWorldBorder().isWithinBounds(box)
                    || !level.hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ),
                            BlockPos.containing(box.maxX, box.maxY, box.maxZ)) || !level.noCollision(target, box)) break;
            target.move(net.minecraft.world.entity.MoverType.SELF, step);
            if (target.position().distanceToSqr(end) > .0001) break;
        }
    }

    public static void escapeWater(LiveActorContext actor, StateView state) {
        if (cc.sighs.dndturn.platform.server.character.SaveService.roll(actor.body(),
                cc.sighs.dndturn.domain.character.Ability.WIS, 12, "water",
                new java.util.Random(actor.body().getRandom().nextLong())).success()) return;
        var body = actor.body();
        if (!(body instanceof EnderMan) || body.isPassenger()) return;
        var level = actor.level();
        var origin = body.blockPosition();
        var start = body.position();
        for (var pos : BlockPos.withinManhattan(origin, 4, 4, 4)) {
            var end = pos.getBottomCenter();
            if (end.distanceToSqr(start) > 16 || !state.region().containsPoint(end.x, end.y, end.z)
                    || level.isOutsideBuildHeight(pos.below()) || level.isOutsideBuildHeight(pos.above(3))
                    || !level.hasChunksAt(pos.offset(-1, -1, -1), pos.offset(1, 3, 1))) continue;
            var box = body.getDimensions(body.getPose()).makeBoundingBox(end);
            if (!level.getWorldBorder().isWithinBounds(box) || !level.noCollision(body, box)
                    || level.containsAnyLiquid(box) || !level.loadedAndEntityCanStandOnFace(pos.below(), body, Direction.UP))
                continue;
            actor.verifyCurrent();
            body.teleportTo(end.x, end.y, end.z);
            return;
        }
    }

    private record Landing(BlockPos pos, Direction support) {}

    static boolean available(LiveActorContext actor, LivingEntity target, StateView state, MobAction action) {
        var body = actor.body();
        double gap = BodyDistance.squared(body.getBoundingBox(), target.getBoundingBox());
        if (body instanceof Shulker shulker) {
            boolean shut = ((ShulkerAccess)shulker).dndturn$peek() == 0;
            boolean threatened = body.getHealth() < body.getMaxHealth() / 2 && gap > 1
                    && (target.isHolding(Items.BOW) || target.isHolding(Items.CROSSBOW) || target.isHolding(Items.TRIDENT));
            return switch (action.id()) {
                case "open" -> shut && !threatened;
                case "close" -> !shut && threatened;
                case "teleport" -> !shut && !threatened && gap > 36 && landing(actor, target, state, 8) != null;
                case "bullet" -> !shut && !threatened;
                default -> false;
            };
        }
        if (action.id().equals("wind_charge")) return body instanceof net.minecraft.world.entity.monster.breeze.Breeze;
        if (action.kind() != MobAction.Kind.SPECIAL) return true;
        return switch (action.id()) {
            case "jump" -> action.activation() == MobAction.Activation.JUMP
                    && (body instanceof net.minecraft.world.entity.monster.breeze.Breeze ? gap <= 1 : gap > 1)
                    && jumpPath(actor, target, state) != null;
            case "teleport" -> body instanceof EnderMan && gap > 1 && landing(actor, target, state, 15) != null;
            case "drink" -> body instanceof Witch && body.getHealth() <= body.getMaxHealth() / 2;
            case "mirror" -> body instanceof Illusioner && !body.hasEffect(MobEffects.INVISIBILITY)
                    && actor.state().runtime().effects().values().stream().noneMatch(e -> e.definition().equals(MIRROR_COOLDOWN));
            case "blind" -> body instanceof Illusioner illusioner && illusioner.getTarget() == target
                    && !target.hasEffect(MobEffects.BLINDNESS)
                    && actor.state().runtime().effects().values().stream().noneMatch(e -> e.definition().equals(BLIND_COOLDOWN)
                        || e.definition().equals(LAST_BLIND) && e.focus() != null && e.focus().target().equals(target.getUUID()))
                    && actor.level().getCurrentDifficultyAt(body.blockPosition()).isHarderThan(2);
            default -> false;
        };
    }

    private static Landing landing(LiveActorContext actor, LivingEntity target, StateView state, int radius) {
        var body = actor.body();
        var level = actor.level();
        var origin = body.blockPosition();
        var shell = body instanceof Shulker;
        var direction = target.position().subtract(body.position());
        double length = direction.length();
        if (length < 1) return null;
        var desired = BlockPos.containing(body.position().add(direction.normalize().scale(Math.min(radius, length - 1))));
        Landing best = null;
        double distance = body.distanceToSqr(target);
        for (var cursor : BlockPos.betweenClosed(desired.offset(-2, -2, -2), desired.offset(2, 2, 2))) {
            var pos = cursor.immutable();
            var point = pos.getBottomCenter();
            double gap = point.distanceToSqr(target.position());
            if (gap >= distance || (shell ? origin.distChessboard(pos) > radius
                    : point.distanceToSqr(body.position()) > radius * radius)) continue;
            var box = body.getDimensions(body.getPose()).makeBoundingBox(point);
            if (level.isOutsideBuildHeight(pos.below()) || level.isOutsideBuildHeight(pos.above(3))
                    || !level.hasChunksAt(pos.offset(-2, -1, -2), pos.offset(2, 3, 2))
                    || !level.getWorldBorder().isWithinBounds(box) || !state.region().containsPoint(point.x, point.y, point.z)
                    || !level.noCollision(body, box) || level.containsAnyLiquid(box)
                    || target.getBoundingBox().intersects(box)) continue;
            if (body instanceof ShulkerAccess access) {
                for (Direction face : Direction.values()) if (access.dndturn$canStayAt(pos, face)) {
                    best = new Landing(pos, face);
                    distance = gap;
                    break;
                }
            } else if (level.loadedAndEntityCanStandOnFace(pos.below(), body, Direction.UP)) {
                best = new Landing(pos, Direction.DOWN);
                distance = gap;
            }
        }
        return best;
    }

    private static java.util.List<net.minecraft.world.phys.Vec3> jumpPath(
            LiveActorContext actor, LivingEntity target, StateView state) {
        var body = actor.body();
        if (body.isPassenger() || body.isVehicle() || !body.onGround()) return null;
        var level = actor.level();
        var start = body.position();
        var heading = target.position().subtract(start).multiply(1, 0, 1);
        boolean retreat = body instanceof net.minecraft.world.entity.monster.breeze.Breeze;
        if (heading.lengthSqr() < .01) return null;
        double distance = retreat ? 4 : Math.min(4, heading.length() - (body.getBbWidth() + target.getBbWidth()) / 2 - .25);
        if (distance <= 0) return null;
        var delta = heading.normalize().scale(retreat ? -distance : distance);
        for (int height : new int[]{0, 1, 2, -1, -2}) {
            var end = start.add(delta).add(0, height, 0);
            var floor = BlockPos.containing(end).below();
            if (!level.hasChunksAt(floor.offset(-3, -1, -3), floor.offset(3, 6, 3))
                    || !level.loadedAndEntityCanStandOnFace(floor, body, Direction.UP)) continue;
            var path = new java.util.ArrayList<net.minecraft.world.phys.Vec3>();
            var old = start;
            for (int i = 1; i <= 12; i++) {
                double t = i / 12.0;
                double y = t <= .5 ? 8 * t * (1 - t) : 2 - (2 - height) * Math.pow(2 * t - 1, 2);
                var point = start.add(delta.scale(t)).add(0, y, 0);
                var box = body.getBoundingBox().move(old.subtract(start)).expandTowards(point.subtract(old));
                if (!state.region().containsPoint(point.x, point.y, point.z)
                        || !level.getWorldBorder().isWithinBounds(box) || !level.noCollision(body, box)
                        || level.containsAnyLiquid(box)) break;
                path.add(point);
                old = point;
            }
            if (path.size() == 12) return path;
        }
        return null;
    }

    static void spellCast(LiveActorContext actor, LivingEntity target, ActionExecutionCoordinator.Execution execution,
                          MobAction action, int roundTicks) {
        boolean blind = action.id().equals("blind");
        if (!blind && !action.id().equals("mirror")) return;
        var states = ServerRuntime.encounters(actor.level().getServer()).actorStates();
        var current = states.state(actor.id());
        var operation = execution.actionOperation();
        long revision = current.revision() + 1;
        var changes = new java.util.ArrayList<ActorStates.Change>();
        changes.add(new ActorStates.Apply(new EffectInstance(UUID.randomUUID(), operation,
                blind ? BLIND_COOLDOWN : MIRROR_COOLDOWN, 1, Math.ceilDiv(blind ? 180 : 340, roundTicks),
                revision, 1, actor.id(), ContentMobActions.ACTION)));
        if (blind) {
            var encounter = execution.snapshot().encounterId();
            var owner = states.content().participant(encounter, actor.id());
            var victim = states.content().participant(encounter, target.getUUID());
            var focus = new EffectInstance.Focus(actor.instance(), owner.continuity(), target.getUUID(),
                    new LiveActorContext(target).instance(), victim.continuity(), action.id(), owner.contentRevision(),
                    execution.snapshot().intent().behaviorVersion());
            changes.add(new ActorStates.Apply(new EffectInstance(UUID.randomUUID(), operation, LAST_BLIND,
                    1, 0, revision, 1, actor.id(), ContentMobActions.ACTION, revision, focus)));
        }
        states.command(actor, new ActorStates.Command(UUID.randomUUID(), actor.id(), current.revision(), changes, operation));
    }

    static boolean execute(LiveActorContext actor, LivingEntity target, StateView state, MobAction action) {
        var body = actor.body();
        return switch (action.id()) {
            case "jump" -> {
                var path = jumpPath(actor, target, state);
                if (path == null) yield false;
                for (var point : path) {
                    actor.verifyCurrent();
                    body.move(net.minecraft.world.entity.MoverType.SELF, point.subtract(body.position()));
                    if (body.position().distanceToSqr(point) > .0001) yield false;
                }
                yield true;
            }
            case "open", "close" -> {
                int peek = action.id().equals("open") ? 100 : 0;
                var access = (ShulkerAccess)body;
                access.dndturn$peek(peek);
                yield access.dndturn$peek() == peek;
            }
            case "teleport" -> {
                var landing = landing(actor, target, state, body instanceof Shulker ? 8 : 15);
                if (landing == null) yield false;
                var point = landing.pos().getBottomCenter();
                body.teleportTo(point.x, point.y, point.z);
                if (body instanceof ShulkerAccess access && body.blockPosition().equals(landing.pos()))
                    access.dndturn$attach(landing.support());
                yield body.position().distanceToSqr(point) < .01;
            }
            case "drink" -> {
                var potion = PotionContents.createItemStack(Items.POTION, Potions.HEALING);
                var before = body.getHealth();
                potion.finishUsingItem(actor.level(), body);
                yield body.getHealth() > before;
            }
            case "mirror" -> body.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, 1200), body);
            case "blind" -> target.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 400), body);
            default -> throw new IllegalArgumentException("unsupported special");
        };
    }
}
