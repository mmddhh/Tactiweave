package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.Consumer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

/** One pair at a time. A selector probe never starts a goal or acquires a control flag. */
final class EntityAudit {
    static final int HOLD = 12, RELEASE = 4, REENTRY = 4;
    record Result(String type, String status, int control, int held, int released, int reentered, String evidence) {}
    private final GameTestHelper helper;
    private final ServerLevel level;
    private final BlockPos outside, inside;
    private final ServerPlayer a, b;
    private final List<Result> results = new ArrayList<>();
    private final Queue<EntityType<?>> types = new ArrayDeque<>();
    private final List<Entity> spawned = new ArrayList<>();
    private final Consumer<EntityJoinLevelEvent> joins = this::joined;
    private final Consumer<LivingIncomingDamageEvent> damage = this::damaged;
    private final Consumer<List<Result>> finish;
    private final Runnable cleanup;
    private Probe control, field;
    private UUID id;
    private int tick, beforeRelease, outsideCalls, resumed;
    private boolean member, playerTurn, firstLeak;
    private String name;

    EntityAudit(GameTestHelper helper, BlockPos outside, BlockPos inside, Runnable cleanup, Consumer<List<Result>> finish) {
        this.helper = helper;
        this.level = helper.getLevel();
        this.outside = outside;
        this.inside = inside;
        this.finish = finish;
        this.cleanup = cleanup;
        a = TestPlayers.survival(helper);
        b = TestPlayers.survival(helper);
        for (var player : List.of(a, b)) player.getAttribute(Attributes.MAX_HEALTH).setBaseValue(500);
        for (var base : List.of(outside, inside)) {
            for (var p : BlockPos.betweenClosed(base.offset(-4, -1, -4), base.offset(4, 3, 4)))
                level.setBlockAndUpdate(p, (p.getY() < base.getY() ? Blocks.OBSIDIAN : Blocks.AIR).defaultBlockState());
        }
        BuiltInRegistries.ENTITY_TYPE.stream().filter(t -> key(t).startsWith("minecraft:"))
            .sorted(Comparator.comparing(EntityAudit::key)).forEach(types::add);
    }

    private static String key(EntityType<?> type) { return BuiltInRegistries.ENTITY_TYPE.getKey(type).toString(); }

    private static final class Probe extends Goal {
        final Mob mob;
        final Vec3 origin;
        final Map<String, String> observations = new LinkedHashMap<>();
        final float health;
        int calls;
        Probe(Mob mob) {
            this.mob = mob;
            origin = mob.position();
            health = mob.getHealth();
            mob.goalSelector.addGoal(100, this);
        }
        @Override public boolean canUse() {
            calls++;
            return false;
        }
        void note(String event, int time, String detail) {
            observations.putIfAbsent(event, "t+" + time + " " + event + " " + detail);
        }
        void sample(int time, ServerPlayer target) {
            if (calls > 0) note("行为选择器", time, "canUse");
            if (mob.isRemoved()) note("移除", time, String.valueOf(mob.getRemovalReason()));
            if (mob.getHealth() != health) note("生命", time, health + " → " + mob.getHealth());
            if (mob.getTarget() != target) note("目标变化", time, "");
            if (!mob.getNavigation().isDone()) note("寻路", time, "");
            if (mob.position().distanceToSqr(origin) > .01) note("位移", time, "");
            for (var goal : mob.goalSelector.getAvailableGoals()) if (goal.isRunning())
                note("原生目标", time, goal.getGoal().getClass().getSimpleName());
        }
    }

    private void joined(EntityJoinLevelEvent event) {
        var entity = event.getEntity();
        if (event.getLevel() != level || entity instanceof ServerPlayer) return;
        boolean inField = entity.position().distanceToSqr(Vec3.atCenterOf(inside)) < 400;
        if (!inField && entity.position().distanceToSqr(Vec3.atCenterOf(outside)) >= 400) return;
        spawned.add(entity);
        if (field == null || tick >= HOLD) return;
        var probe = inField ? field : control;
        if (entity instanceof Projectile shot && shot.getOwner() == probe.mob)
            probe.note("发射", tick + 1, key(entity.getType()) + " " + caller());
        else probe.note("附近生成", tick + 1, key(entity.getType()) + " " + caller());
    }

    private void damaged(LivingIncomingDamageEvent event) {
        if (field == null || tick >= HOLD) return;
        for (var probe : List.of(control, field)) if (event.getSource().getEntity() == probe.mob)
            probe.note("伤害请求", tick + 1, key(event.getEntity().getType()) + " " + caller());
    }

    private static String caller() {
        return StackWalker.getInstance().walk(frames -> frames.filter(f -> f.getClassName().startsWith("net.minecraft.world.entity."))
            .filter(f -> !f.getMethodName().contains("$")).limit(4).map(f -> f.getFileName() + ":" + f.getLineNumber() + " " + f.getMethodName()).reduce((x,y) -> x + " ← " + y).orElse(""));
    }

    void start() {
        NeoForge.EVENT_BUS.addListener(joins);
        NeoForge.EVENT_BUS.addListener(damage);
        advance();
    }

    private void advance() {
        try {
            if (field == null) {
                if (types.isEmpty()) {
                    close();
                    finish.accept(results);
                    return;
                }
                begin(types.remove());
            } else sample();
            helper.runAfterDelay(1, this::advance);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void reset(ServerPlayer player, BlockPos base) {
        player.removeAllEffects();
        player.clearFire();
        player.setHealth(player.getMaxHealth());
        player.setDeltaMovement(Vec3.ZERO);
        player.setPos(base.getX() + .5, base.getY(), base.getZ() + .5);
    }

    private void begin(EntityType<?> type) {
        name = key(type);
        if (type == EntityType.ENDER_DRAGON || type == EntityType.WITHER || type == EntityType.PLAYER || type == EntityType.FISHING_BOBBER) {
            skip("需要专用场景");
            return;
        }
        if (!DefaultAttributes.hasSupplier(type)) {
            skip("无生物属性，未执行 AI 探针");
            return;
        }
        var first = type.create(level, EntitySpawnReason.COMMAND);
        if (!(first instanceof Mob left)) {
            skip("非 Mob，未执行 AI 探针");
            return;
        }
        var right = (Mob)type.create(level, EntitySpawnReason.COMMAND);
        reset(a, outside);
        reset(b, inside);
        tick = 0;
        control = prepare(left, a);
        field = prepare(right, b);
        member = playerTurn = true;
        enter(left, right);
    }

    private void enter(Mob left, Mob right) {
        var service = ServerRuntime.encounters(level.getServer());
        service.lifecycle().requestStart(b, UUID.randomUUID());
        id = service.encounterOf(b.getUUID());
        helper.assertTrue(id != null && !service.isMember(a.getUUID()) && !service.isMember(left.getUUID()), "Invalid audit domains: " + name);
        member &= id.equals(service.encounterOf(right.getUUID()));
        // Candidate activation can reroll initiative once.
        for (int turn = 0; turn < 2 && member && right.getUUID().equals(service.state(id).current()); turn++)
            service.combat().endCurrentTurn(id, UUID.randomUUID(), service.state(id).version());
        playerTurn &= b.getUUID().equals(service.state(id).current());
    }

    private Probe prepare(Mob mob, ServerPlayer player) {
        mob.setPos(player.getX() + 2.5, player.getY(), player.getZ());
        mob.setPersistenceRequired();
        helper.assertTrue(level.addFreshEntity(mob), "Could not place " + name);
        target(mob, player);
        return new Probe(mob);
    }

    private void target(Mob mob, ServerPlayer player) {
        mob.setTarget(player);
        if (mob.getTarget() != player) mob.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, player);
    }

    private void skip(String why) { results.add(new Result(name, "未验证", 0, 0, 0, 0, why)); }

    private void sample() {
        tick++;
        var service = ServerRuntime.encounters(level.getServer());
        if (tick <= HOLD) {
            member &= id.equals(service.encounterOf(field.mob.getUUID()));
            playerTurn &= id.equals(service.encounterOf(b.getUUID())) && b.getUUID().equals(service.state(id).current());
            control.sample(tick, a);
            field.sample(tick, b);
            if (tick == HOLD) {
                beforeRelease = field.calls;
                outsideCalls = control.calls;
                firstLeak = member && playerTurn && (beforeRelease > 0 || field.observations.containsKey("原生目标"));
                stop();
            }
        } else if (tick == HOLD + RELEASE) {
            resumed = field.calls - beforeRelease;
            if (!field.mob.isAlive() || !control.mob.isAlive()) {
                results.add(new Result(name, firstLeak ? "AI 泄漏" : "无法重入", outsideCalls, beforeRelease, resumed, -1, "退出后样本已失效"));
                clearPair();
                return;
            }
            target(field.mob, b);
            enter(control.mob, field.mob);
        } else if (tick > HOLD + RELEASE) {
            member &= id.equals(service.encounterOf(field.mob.getUUID()));
            playerTurn &= id.equals(service.encounterOf(b.getUUID())) && b.getUUID().equals(service.state(id).current());
            if (tick < HOLD + RELEASE + REENTRY) return;
            int reentered = field.calls - beforeRelease - resumed;
            stop();
            String status;
            if (firstLeak) status = "AI 泄漏";
            else if (!member) status = "未持续入战";
            else if (!playerTurn) status = "回合变化";
            else if (reentered > 0) status = "AI 泄漏";
            else if (outsideCalls == 0) status = "对照未触发";
            else if (resumed == 0) status = "恢复待查";
            else if (field.observations.keySet().stream().anyMatch(k -> !k.equals("位移"))) status = "行为待查";
            else status = "通过";
            results.add(new Result(name, status, outsideCalls, beforeRelease, resumed, reentered,
                "A · " + String.join(" / ", control.observations.values()) + " | B · " + String.join(" / ", field.observations.values())));
            clearPair();
        }
    }

    private void stop() {
        var service = ServerRuntime.encounters(level.getServer());
        var current = service.encounterOf(b.getUUID());
        if (current != null) service.lifecycle().stop(current);
    }
    private void clearPair() {
        field = control = null;
        for (var entity : List.copyOf(spawned)) entity.discard();
        spawned.clear();
    }
    private boolean closed;
    private void close() {
        if (closed) return;
        closed = true;
        NeoForge.EVENT_BUS.unregister(joins);
        NeoForge.EVENT_BUS.unregister(damage);
        stop();
        clearPair();
        for (var player : List.of(a,b)) level.getServer().getPlayerList().remove(player);
        cleanup.run();
    }
}