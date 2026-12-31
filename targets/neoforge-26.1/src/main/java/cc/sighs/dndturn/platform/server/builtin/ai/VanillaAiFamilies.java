package cc.sighs.dndturn.platform.server.builtin.ai;

import cc.sighs.dndturn.domain.ai.AiDefinition;
import cc.sighs.dndturn.domain.fact.ActorFacts;
import cc.sighs.dndturn.platform.server.ai.AiDefinitions;
import cc.sighs.dndturn.platform.server.ai.MovementPorts;
import cc.sighs.dndturn.platform.server.ai.NavigationMovementPort;
import cc.sighs.dndturn.platform.server.entity.LiveActorContext;
import cc.sighs.dndturn.domain.spatial.GridCell;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import java.util.*;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import cc.sighs.dndturn.domain.encounter.StateView;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.zombie.Zombie;

/** Native type evidence is confined to startup registration, never the standard planner. */
public final class VanillaAiFamilies {
    private VanillaAiFamilies() {}
    public static void register() {
        MovementPorts.register(new MovementPorts.Registration("dndturn:boar_navigation", 1, 10, new BoarNavigation()));
        MovementPorts.register(new MovementPorts.Registration("dndturn:climbing", 1, 10, new Climbing()));
        MovementPorts.register(new MovementPorts.Registration("dndturn:nautilus_charge", 1, 10, new NautilusCharge()));
        MovementPorts.register(new MovementPorts.Registration("dndturn:mount_walk", 1, 10, new MountWalk()));
        MovementPorts.register(new MovementPorts.Registration("dndturn:flank", 1, 10, new Flanking()));
        register("dndturn:zombie_combat", mob -> ground(mob) && mob instanceof Zombie,
                AiDefinition.TargetPreference.VISIBLE_PLAYERS_OR_HOSTILE_ACTORS);
        register("dndturn:enderman_combat", mob -> ground(mob) && mob instanceof EnderMan,
                AiDefinition.TargetPreference.COMMITTED_OR_HOSTILE_ACTORS);
    }
    private static final class Climbing extends NavigationMovementPort {
        @Override public boolean matches(Mob mob) {
            return mob.getType() == EntityType.SPIDER || mob.getType() == EntityType.CAVE_SPIDER;
        }
        @Override protected boolean controlledFlight() { return true; }
        @Override public MovementPorts.Driver start(Mob mob, List<GridCell> route) {
            return volumeDriver(mob, route, false);
        }
        @Override public boolean gripsSurface(Mob actor) {
            return !actor.onGround() && !actor.isInWater() && supported(actor, actor.getBoundingBox());
        }
        @Override protected boolean supported(Mob actor, AABB box) {
            var level = actor.level();
            var reach = box.inflate(.49, .01, .49).expandTowards(0, .55, 0);
            var first = BlockPos.containing(reach.minX, reach.minY, reach.minZ);
            var last = BlockPos.containing(reach.maxX, reach.maxY, reach.maxZ);
            if (!level.hasChunksAt(first, last)) return false;
            if (level.getBlockCollisions(actor, reach).iterator().hasNext()) return true;
            for (var pos : BlockPos.betweenClosed(first, last))
                if (box.intersects(new AABB(pos)) && level.getBlockState(pos).is(Blocks.COBWEB)) return true;
            return false;
        }

        @Override public Set<UUID> sensedThroughTerrain(LiveActorContext actor, StateView state) {
            var level = actor.level();
            var body = actor.body().getBoundingBox();
            var open = new ArrayDeque<BlockPos>();
            for (var pos : BlockPos.betweenClosed(BlockPos.containing(body.minX, body.minY, body.minZ),
                    BlockPos.containing(body.maxX, body.maxY, body.maxZ)))
                if (body.intersects(new AABB(pos))) open.add(pos.immutable());
            var visited = new HashSet<BlockPos>();
            var web = new ArrayList<AABB>();
            while (!open.isEmpty() && visited.size() < 512 && web.size() < 96) {
                var pos = open.removeFirst();
                if (!visited.add(pos) || !state.region().containsPoint(pos.getX()+.5, pos.getY()+.5, pos.getZ()+.5)
                        || !level.hasChunkAt(pos) || !level.getBlockState(pos).is(Blocks.COBWEB)) continue;
                web.add(new AABB(pos));
                for (var direction : net.minecraft.core.Direction.values()) open.addLast(pos.relative(direction));
            }
            if (web.isEmpty()) return Set.of();
            var sensed = new HashSet<UUID>();
            for (UUID id : state.order()) {
                if (level.getEntity(id) instanceof net.minecraft.world.entity.LivingEntity bodyEntity
                        && web.stream().anyMatch(bodyEntity.getBoundingBox()::intersects)) sensed.add(id);
            }
            return Set.copyOf(sensed);
        }
    }

    private static final class NautilusCharge extends NavigationMovementPort {
        @Override public boolean matches(Mob mob) { return mob.getType() == EntityType.ZOMBIE_NAUTILUS; }
        @Override protected double stepLength() { return .5; }
        @Override public List<GridCell> plan(LiveActorContext actor, StateView state,
                cc.sighs.dndturn.domain.action.ActionIntent intent, GridCell target, Runnable budget) {
            if (intent.capability() != cc.sighs.dndturn.domain.action.ActionIntent.Capability.ATTACK)
                return super.plan(actor, state, intent, target, budget);
            var probe = new cc.sighs.dndturn.platform.spatial.MinecraftCellProbe(actor.level(), actor.body(), state.region());
            var start = cc.sighs.dndturn.platform.spatial.MinecraftCoordinates.cell(actor.body().blockPosition());
            int steps = start.chebyshev(target);
            if (steps == 0 || steps > 12) throw new IllegalStateException("charge outside detection range");
            var path = new ArrayList<GridCell>();
            var previous = start;
            for (int i = 1; i <= steps; i++) {
                budget.run();
                double t = (double)i / steps;
                var cell = new GridCell(start.x() + (int)Math.round((target.x() - start.x()) * t),
                        start.y() + (int)Math.round((target.y() - start.y()) * t),
                        start.z() + (int)Math.round((target.z() - start.z()) * t));
                if (probe.volumeTraversalCost(previous, cell, true) == 0) break;
                path.add(cell);
                var feet = new net.minecraft.world.phys.Vec3(cell.x() + .5, cell.y(), cell.z() + .5);
                if (cc.sighs.dndturn.platform.server.ability.AbilityAdapterRegistry.facts(intent)
                        .canPlanExecutionFrom(actor, intent, feet)) return List.copyOf(path);
                previous = cell;
            }
            throw new IllegalStateException("underwater charge obstructed");
        }
    }

    private static final class MountWalk extends NavigationMovementPort {
        @Override public boolean matches(Mob mob) {
            return mob.getType() == EntityType.CAMEL_HUSK || mob.getType() == EntityType.ZOMBIE_HORSE;
        }

        @Override public MovementPorts.Driver start(Mob mob, List<GridCell> route) {
            if (mob.isPassenger() || mob.hasControllingPassenger()) throw new IllegalStateException("rider has control");
            if (!mob.onGround() || mob.isInWater() || route.stream().anyMatch(c -> c.y() != mob.getBlockY()))
                return super.start(mob, route);
            return volumeDriver(mob, route, false);
        }

        @Override protected boolean supported(Mob mob, AABB box) {
            if (mob.isPassenger() || mob.hasControllingPassenger()) return false;
            var support = new AABB(box.minX, box.minY - .02, box.minZ, box.maxX, box.minY, box.maxZ);
            return mob.level().getBlockCollisions(mob, support).iterator().hasNext();
        }
    }

    private static final class Flanking extends NavigationMovementPort {
        @Override public boolean matches(Mob actor) { return actor.getType() == EntityType.SILVERFISH; }

        @Override protected Set<GridCell> preferredGoals(LiveActorContext actor, Set<GridCell> goals, Runnable budget) {
            var mob = (Mob)actor.body();
            var target = mob.getTarget();
            if (target == null || goals.size() < 2 || !mob.hasLineOfSight(target)) return goals;
            var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.encounters(actor.level().getServer());
            var id = runtime.encounterOf(actor.id());
            if (id == null || !id.equals(runtime.encounterOf(target.getUUID()))) return goals;
            for (var member : runtime.state(id).order()) {
                budget.run();
                if (!(actor.level().getEntity(member) instanceof Mob other) || other == mob || !matches(other)
                        || !other.isAlive() || other.getTarget() != target || other.distanceToSqr(target) > 4
                        || !mob.hasLineOfSight(other)) continue;
                var axis = other.position().subtract(target.position());
                var opposite = new HashSet<GridCell>();
                for (var cell : goals) {
                    var offset = new net.minecraft.world.phys.Vec3(cell.x()+.5, cell.y(), cell.z()+.5).subtract(target.position());
                    if (axis.dot(offset) < 0) opposite.add(cell);
                }
                if (!opposite.isEmpty()) return opposite;
            }
            return goals;
        }
    }

    private static final class BoarNavigation extends NavigationMovementPort {
        @Override public boolean matches(Mob mob) {
            return ground(mob) && (mob.getType() == EntityType.HOGLIN || mob.getType() == EntityType.ZOGLIN);
        }

        @Override protected Set<GridCell> preferredGoals(LiveActorContext actor, Set<GridCell> goals, Runnable budget) {
            if (goals.size() < 2) return goals;
            var runtime = cc.sighs.dndturn.platform.server.runtime.ServerRuntime.encounters(actor.level().getServer());
            var definition = runtime.actorStates().content().mob(runtime.encounterOf(actor.id()), actor.body());
            if (!definition.passives().contains(cc.sighs.dndturn.domain.mob.MobDefinition.Trait.AVOID_WARPED_FUNGUS))
                return goals;
            var origin = actor.body().blockPosition();
            var fungi = new ArrayList<BlockPos>();
            for (var pos : BlockPos.betweenClosed(origin.offset(-6, -6, -6), origin.offset(6, 6, 6))) {
                if (origin.distSqr(pos) > 36) continue;
                budget.run();
                if (actor.level().hasChunkAt(pos) && actor.level().getBlockState(pos).is(Blocks.WARPED_FUNGUS))
                    fungi.add(pos.immutable());
                if (fungi.size() == 32) break;
            }
            if (fungi.isEmpty()) return goals;
            var preferred = new HashSet<GridCell>();
            double best = -1;
            for (var cell : goals) {
                var feet = new BlockPos(cell.x(), cell.y(), cell.z());
                double gap = fungi.stream().mapToDouble(feet::distSqr).min().orElseThrow();
                if (gap > best) {
                    preferred.clear();
                    best = gap;
                }
                if (gap == best) preferred.add(cell);
            }
            return preferred;
        }
    }

    private static boolean ground(Mob mob) { return mob instanceof PathfinderMob && mob.getNavigation() instanceof GroundPathNavigation; }
    private static void register(String id, java.util.function.Predicate<Mob> matches, AiDefinition.TargetPreference preference) {
        AiDefinitions.registerFamily(new AiDefinitions.Family(id, 1, 0, matches,
                new AiDefinition(id, 1, "dndturn:shared_ground", Set.of("BOUNDED_PROPOSALS"), preference,
                        AiDefinition.Positioning.GROUND_OPPORTUNITY, AiDefinition.ResourcePreference.CONSERVATIVE,
                        AiDefinition.RiskPreference.AUDITED_OPPORTUNITIES_ONLY, ActorFacts.DECISION,
                        new AiDefinition.Provenance(AiDefinition.Source.AUDITED_NATIVE_FAMILY, id, 1,
                                "Minecraft 26.1 / NeoForge 26.1.2.84; capability authorization remains independent"))));
    }
}
