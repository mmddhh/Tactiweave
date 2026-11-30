package cc.sighs.twclassical;

import cc.sighs.tactiweave.platform.server.character.CharacterResources;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Map;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.Commands;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import cc.sighs.tactiweave.domain.character.Ability;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.SleepFinishedTimeEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/** One Minecraft hour is 1,000 ticks. Camping advances only while present, stationary and out of combat. */
final class ClassicalRest {
    private static final int HOUR = 1000;
    private ClassicalRest() {}
    static void register() {
        NeoForge.EVENT_BUS.addListener(ClassicalRest::commands);
        NeoForge.EVENT_BUS.addListener(ClassicalRest::tick);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ClassicalRest::sleepVote);
    }

    private static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("tactiweave").then(Commands.literal("rest")
                .executes(context -> {
                    var player = context.getSource().getPlayerOrException();
                    var rest = data(player);
                    player.sendSystemMessage(Component.translatable("rest.twclassical.progress",
                            rest.getIntOr("elapsed", 0), rest.getIntOr("dice", 0)));
                    return 1;
                }).then(Commands.literal("dice").then(Commands.argument("count", IntegerArgumentType.integer(0, 20))
                .executes(context -> {
                    var player = context.getSource().getPlayerOrException();
                    int count = IntegerArgumentType.getInteger(context, "count");
                    var pool = new CharacterResources(player).pools().get("twclassical:hit_dice");
                    if (pool == null || count > pool.available()) {
                        player.sendSystemMessage(Component.translatable("rest.twclassical.insufficient_dice"));
                        return 0;
                    }
                    data(player).putInt("dice", count);
                    player.sendSystemMessage(Component.translatable("rest.twclassical.dice", count));
                    return 1;
                })))));
    }

    private static void recover(ServerPlayer player, CharacterResources resources, UUID operation, boolean longRest) {
        var pools = resources.pools();
        var recovery = new java.util.TreeMap<String, Integer>();
        pools.forEach((id, pool) -> {
            int amount = longRest ? pool.longRecovery() : pool.shortRecovery();
            if (amount > 0 && pool.expended() > 0) recovery.put(id, amount);
        });
        Map<String, Integer> costs = Map.of();
        if (!longRest) {
            var character = ServerRuntime.encounters(player.level().getServer()).actorStates()
                    .state(player.getUUID()).persistent().character();
            int level = character.progression().level();
            String sorcery = "twclassical:sorcerous_restoration", arcane = "twclassical:arcane_recovery";
            if (pools.containsKey(sorcery) && pools.get(sorcery).available() > 0
                    && pools.containsKey("twclassical:sorcery_points") && pools.get("twclassical:sorcery_points").expended() > 0) {
                recovery.put("twclassical:sorcery_points", level / 2);
                costs = Map.of(sorcery, 1);
            }
            if (pools.containsKey(arcane) && pools.get(arcane).available() > 0) {
                int budget = (level + 1) / 2;
                for (int rank = 5; rank > 0; rank--) {
                    String id = "twclassical:spell_slot_" + rank;
                    var slot = pools.get(id);
                    if (slot == null) continue;
                    int count = Math.min(slot.expended(), budget / rank);
                    if (count > 0) {
                        recovery.put(id, count);
                        budget -= count * rank;
                        costs = Map.of(arcane, 1);
                    }
                }
            }
        }
        resources.recover(operation, recovery, costs);
    }

    private static void spendDice(ServerPlayer player, CompoundTag tag, CharacterResources resources, UUID operation,
                                  CompoundTag receipt) {
        int requested = tag.getIntOr("dice", 0);
        tag.remove("dice");
        if (requested <= 0 || player.getHealth() >= player.getMaxHealth()) return;
        var pool = resources.pools().get("twclassical:hit_dice");
        if (pool == null) return;
        var server = player.level().getServer();
        var character = ServerRuntime.encounters(server).actorStates().state(player.getUUID()).persistent().character();
        int sides = ServerRuntime.content(server).current().requireClass(character.progression().classId()).hitDie();
        int modifier = character.abilities().modifier(Ability.CON);
        for (int i = 0; i < Math.min(requested, pool.available()) && player.getHealth() < player.getMaxHealth(); i++) {
            UUID request = UUID.nameUUIDFromBytes((operation + "/die/" + i).getBytes(StandardCharsets.UTF_8));
            if (ServerRuntime.encounters(server).actorStates().receipt(CharacterResources.settlementId(request)) != null
                    || resources.reservations().contains(request))
                throw new IllegalStateException("hit die already reserved or settled; healing outcome requires review");
            var step = new CompoundTag();
            receipt.put("die_" + i, step);
            int roll = 1 + player.getRandom().nextInt(sides);
            step.putInt("roll", roll);
            step.putInt("modifier", modifier);
            var hold = resources.reserve(request, Map.of("twclassical:hit_dice", 1));
            resources.settle(hold, true);
            applyHealing(player, request, "twclassical:hit_dice", Math.max(1, roll + modifier), step);
        }
    }

    private static void applyHealing(ServerPlayer player, UUID request, String source, double amount, CompoundTag receipt) {
        receipt.putString("request", request.toString());
        receipt.putString("target", player.getUUID().toString());
        receipt.putString("instance", ServerRuntime.encounters(player.level().getServer())
                .actorStates().context(player).instance().toString());
        receipt.putDouble("amount", amount);
        receipt.putString("result", "SUBMITTED");
        var settled = cc.sighs.tactiweave.platform.server.damage.CombatNexusAdapter.heal(player.level(), player, player,
            request, source, amount);
        receipt.putString("result", settled.outcome().name());
        receipt.putDouble("recovered", settled.actualRecovery());
        if (settled.outcome() == io.github.fatalitaya.combatnexus.combat.healing.api.HealingSettlement.Outcome.UNKNOWN)
            throw new IllegalStateException("rest healing outcome unknown");
    }

    private static CompoundTag data(ServerPlayer player) {
        var data = player.getPersistentData();
        var persistent = data.getCompoundOrEmpty(Player.PERSISTED_NBT_TAG);
        data.put(Player.PERSISTED_NBT_TAG, persistent);
        var rest = persistent.getCompoundOrEmpty("twclassical:rest");
        persistent.put("twclassical:rest", rest);
        return rest;
    }

    private static void sleepVote(SleepFinishedTimeEvent event) {
        if (event.isCanceled() || !(event.getLevel() instanceof ServerLevel level)) return;
        for (var player : level.players()) if (player.isSleeping()) {
            var tag = data(player);
            tag.putLong("voteTick", level.getGameTime());
            tag.putLong("voteClock", level.getServer().overworld().getDefaultClockTime());
        }
    }

    private static void tick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.isSpectator()) return;
        var level = player.level();
        var runtime = ServerRuntime.existingEncounter(level.getServer());
        if (runtime == null || runtime.actorStates().unavailable(player.getUUID()) != null
                || !runtime.actorStates().state(player.getUUID()).persistent().character().created()) return;
        var tag = data(player);
        long tick = level.getGameTime();
        long clock = level.getServer().overworld().getDefaultClockTime();
        String dimension = level.dimension().identifier().toString();
        boolean sameLevel = dimension.equals(tag.getStringOr("dimension", ""));
        long previous = tag.getLongOr("tick", -1L);
        if (sameLevel && previous == tick) return;
        boolean consecutive = sameLevel && previous == tick - 1;
        double dx = player.getX() - tag.getDoubleOr("x", player.getX());
        double dy = player.getY() - tag.getDoubleOr("y", player.getY());
        double dz = player.getZ() - tag.getDoubleOr("z", player.getZ());
        tag.putString("dimension", dimension);
        tag.putDouble("x", player.getX()); tag.putDouble("y", player.getY()); tag.putDouble("z", player.getZ());
        tag.putLong("tick", tick);
        long vote = tag.getLongOr("voteTick", -10L);
        boolean slept = sameLevel && vote <= tick && tick - vote <= 2 && !player.isSleeping()
                && clock > tag.getLongOr("voteClock", clock) + 1;
        if (slept || tick - vote > 2) tag.remove("voteTick");
        int elapsed = consecutive ? tag.getIntOr("elapsed", 0) : 0;
        boolean interrupted = runtime.isMember(player.getUUID()) || !player.isAlive() || player.hurtTime > 0
                || player.swinging || player.isSprinting() || player.isSwimming() || player.isFallFlying()
                || player.isPassenger() || !slept && dx * dx + dy * dy + dz * dz > 0.0001;
        if (interrupted) { tag.putInt("elapsed", 0); tag.remove("dice"); return; }
        if (elapsed == 0 || !tag.contains("cycle")) tag.putString("cycle", UUID.randomUUID().toString());
        elapsed = elapsed + 1;
        long last = tag.getLongOr("longClock", Long.MIN_VALUE / 2);
        boolean longRest = (slept || elapsed >= 8 * HOUR) && clock - last >= 24L * HOUR;
        if (longRest || elapsed % HOUR == 0) {
            if (tag.contains("settlement") && !tag.getCompoundOrEmpty("settlement").getBooleanOr("complete", false)) return;
            var operation = UUID.nameUUIDFromBytes((player.getUUID() + "/rest/" + tag.getStringOr("cycle", "")
                    + "/" + (longRest ? "long" : Integer.toString(elapsed / HOUR)))
                    .getBytes(StandardCharsets.UTF_8));
            var actor = runtime.actorStates().state(player.getUUID()).persistent().character();
            var definition = ServerRuntime.content(level.getServer()).current().classes().get(actor.progression().classId());
            if (definition == null || !ClassicalDefaults.POLICY.equals(definition.policy())) return;
            var resources = new CharacterResources(player);
            var receipt = new CompoundTag();
            receipt.putString("operation", operation.toString());
            receipt.putLong("tick", tick);
            receipt.putBoolean("long", longRest);
            tag.put("settlement", receipt);
            try {
                if (runtime.actorStates().receipt(operation) != null)
                    throw new IllegalStateException("rest recovery already recorded; healing outcome requires review");
                recover(player, resources, operation, longRest);
                receipt.putBoolean("poolsSettled", true);
                if (longRest) {
                    tag.remove("dice");
                    applyHealing(player, operation, "twclassical:long_rest", Math.max(0, player.getMaxHealth() - player.getHealth()), receipt);
                    tag.putLong("longClock", clock);
                    elapsed = 0;
                } else spendDice(player, tag, resources, operation, receipt);
                receipt.putBoolean("complete", true);
            } catch (RuntimeException failure) {
                receipt.putString("failure", failure.getClass().getSimpleName());
                com.mojang.logging.LogUtils.getLogger().error("Rest settlement {} requires review", operation, failure);
                player.sendSystemMessage(Component.translatable("rest.twclassical.review", operation.toString()));
                return;
            }
            player.sendSystemMessage(Component.translatable(longRest ? "rest.twclassical.long" : "rest.twclassical.short"));
        }
        tag.putInt("elapsed", elapsed);
    }
}
