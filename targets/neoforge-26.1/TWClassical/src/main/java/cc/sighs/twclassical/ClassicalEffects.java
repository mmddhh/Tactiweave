package cc.sighs.twclassical;

import cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters;
import cc.sighs.tactiweave.platform.server.effect.vanilla.EffectAdapters.Adapter;
import cc.sighs.tactiweave.platform.server.effect.vanilla.VanillaEffectRoundController;
import java.util.Set;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

final class ClassicalEffects {
    private ClassicalEffects() {}

    static void register() {
        EffectAdapters.registerRoundPeriod("minecraft:regeneration", 50);
        EffectAdapters.registerRoundPeriod("minecraft:poison", 25);
        EffectAdapters.registerRoundPeriod("minecraft:wither", 40);
        EffectAdapters.registerRoundPeriod("combatnexus:burning", 20);
        EffectAdapters.register(new Adapter("dndturn:native_round_effect", 1,
                e -> e == MobEffects.REGENERATION.value() || e == MobEffects.POISON.value()
                    || e == MobEffects.WITHER.value() || e == MobEffects.ABSORPTION.value()
                    || e == MobEffects.INSTANT_HEALTH.value() || e == MobEffects.INSTANT_DAMAGE.value(),
                Set.of(), (level, actor, effect, ticks) ->
                    effect.getEffect().value().applyEffectTick(level, actor, effect.getAmplifier())));
        EffectAdapters.register(new Adapter("dndturn:omen", 1,
                e -> e == MobEffects.BAD_OMEN.value() || e == MobEffects.RAID_OMEN.value(),
                Set.of(), (level, actor, effect, ticks) -> {
                    boolean raid = effect.is(MobEffects.RAID_OMEN);
                    return VanillaEffectRoundController.settleNativeEffect(level, actor, "omen", raid,
                            step -> omen(level, actor, effect, step, raid));
                }));
        EffectAdapters.register(new Adapter("dndturn:hunger", 1, e -> e == MobEffects.HUNGER.value(),
                Set.of(), (level, actor, effect, ticks) -> {
                    if (actor instanceof Player player)
                        player.causeFoodExhaustion(0.005F * (effect.getAmplifier() + 1) * ticks);
                    return true;
                }));
        EffectAdapters.register(new Adapter("dndturn:saturation", 1, e -> e == MobEffects.SATURATION.value(),
                Set.of(), (level, actor, effect, ticks) -> {
                    if (actor instanceof Player player)
                        player.getFoodData().eat((int) Math.min(20L, (long) (effect.getAmplifier() + 1) * ticks), 1.0F);
                    return true;
                }));
    }

    private static boolean omen(ServerLevel level, LivingEntity actor, MobEffectInstance effect,
                                VanillaEffectRoundController.EffectStep step, boolean raid) {
        if (!(actor instanceof net.minecraft.server.level.ServerPlayer player) || player.isSpectator()) return true;
        var pos=raid ? player.getRaidOmenPosition() : player.blockPosition();
        if (pos==null) return true;
        if (!step.allows(pos)) {
            step.record("omen","REJECTED_POSITION"); return !raid;
        }
        if (!raid) {
            boolean remains=effect.getEffect().value().applyEffectTick(level,actor,effect.getAmplifier());
            boolean converted = !remains && actor.hasEffect(MobEffects.RAID_OMEN);
            step.accepted(converted);
            step.record("omen",remains ? "NO_CONVERSION" : converted ? "CONVERTED_TO_RAID_OMEN" : "CONVERSION_NOT_APPLIED");
            return remains;
        }
        // Vanilla POI search uses radius 64; all dependencies must already be loaded, but only its actual result is an effect destination.
        int chunkRadius=Math.floorDiv(64,16)+1; // PoiManager.getInSquare scans this padded chunk square.
        for(int x=(pos.getX()>>4)-chunkRadius;x<=(pos.getX()>>4)+chunkRadius;x++)
            for(int z=(pos.getZ()>>4)-chunkRadius;z<=(pos.getZ()>>4)+chunkRadius;z++)
            if (!level.hasChunk(x,z)) { step.record("raid","REJECTED_UNLOADED_DEPENDENCY"); return false; }
        var pois=level.getPoiManager().getInRange(t -> t.is(net.minecraft.tags.PoiTypeTags.VILLAGE),pos,64,
            net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.IS_OCCUPIED).limit(4097).toList();
        if (pois.size()>4096) { step.record("raid","REJECTED_POI_BUDGET"); return false; }
        var total=net.minecraft.world.phys.Vec3.ZERO;
        for(var poi:pois) total=total.add(poi.getPos().getX(),poi.getPos().getY(),poi.getPos().getZ());
        var center=pois.isEmpty()?pos:net.minecraft.core.BlockPos.containing(total.scale(1.0/pois.size()));
        var previous=level.getRaidAt(center);
        if (!step.allows(center)
            || previous!=null && !step.allows(previous.getCenter())) {
            step.record("raid","REJECTED_CENTER"); return false;
        }
        var actual=level.getRaids().createOrExtendRaid(player,pos);
        step.accepted(actual != null);
        step.record("raid",actual==null ? "NATIVE_REFUSED" : previous==actual ? "EXTENDED" : "CREATED");
        if (actual!=null) step.record("raid_center",actual.getCenter().toShortString());
        player.clearRaidOmenPosition();
        return false;
    }
}
