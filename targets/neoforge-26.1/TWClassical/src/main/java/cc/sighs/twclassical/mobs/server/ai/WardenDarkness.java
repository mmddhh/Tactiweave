package cc.sighs.twclassical.mobs.server.ai;

import cc.sighs.tactiweave.platform.server.effect.vanilla.ParticipantTurnSettled;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.monster.warden.Warden;

public final class WardenDarkness {
    private WardenDarkness() {}
    public static void endTurn(ParticipantTurnSettled turn) {
        if (!(turn.actor instanceof Warden warden) || !warden.isAlive() || warden.isNoAi()) return;
        long round = turn.encounter.round();
        if (round > 0 && round * turn.ticks / 120 == (round - 1) * turn.ticks / 120) return;
        var level = (ServerLevel)warden.level();
        for (var member : turn.encounter.members().keySet()) {
            if (!(level.getEntity(member) instanceof ServerPlayer player) || !player.isAlive()
                || !player.gameMode.isSurvival() || warden.isAlliedTo(player) || warden.distanceToSqr(player) >= 400) continue;
            var existing = player.getEffect(MobEffects.DARKNESS);
            if (existing == null || existing.endsWithin(199))
                player.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 260, 0, false, false), warden);
        }
    }
}
