package cc.sighs.tactiweave.platform.server.damage;

import cc.sighs.tactiweave.platform.diagnostics.DebugDiagnostics;
import cc.sighs.tactiweave.platform.network.AttackFeedback;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.PacketDistributor;

public final class AttackFeedbackSender {
    private AttackFeedbackSender() {}

    public static void show(Entity target, boolean missed) {
        if (!(target.level() instanceof ServerLevel level)) return;
        var payload = new AttackFeedback(target.getId(), target.getUUID(), missed);
        try {
            PacketDistributor.sendToPlayersNear(level, null, target.getX(), target.getY(), target.getZ(), 32, payload);
        } catch (RuntimeException failure) {
            DebugDiagnostics.log("ATTACK_FEEDBACK_FAILED", () -> DebugDiagnostics.failure(failure));
        }
    }
}
