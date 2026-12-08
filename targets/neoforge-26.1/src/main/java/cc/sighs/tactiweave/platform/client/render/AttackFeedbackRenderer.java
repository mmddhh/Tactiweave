package cc.sighs.tactiweave.platform.client.render;

import cc.sighs.tactiweave.platform.client.ClientSession;
import cc.sighs.tactiweave.platform.network.AttackFeedback;
import java.util.ArrayDeque;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ExtractLevelRenderStateEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class AttackFeedbackRenderer {
    private static final int LIFETIME_MS = 1100;
    private static final ArrayDeque<Label> labels = new ArrayDeque<>();
    private static ClientLevel world;
    private record Label(Vec3 position, boolean missed, long started) {}

    private AttackFeedbackRenderer() {}

    private static void useWorld(ClientLevel level) {
        if (world != level) {
            labels.clear();
            world = level;
        }
    }

    public static void receive(AttackFeedback payload, IPayloadContext context) {
        ClientSession.enqueue(context, () -> {
            var level = Minecraft.getInstance().level;
            useWorld(level);
            if (level == null) return;
            var target = level.getEntity(payload.entityId());
            if (target == null || !target.getUUID().equals(payload.target())) return;
            if (labels.size() >= 64) labels.removeFirst();
            labels.addLast(new Label(target.position().add(0, target.getBbHeight() + .25, 0),
                payload.missed(), net.minecraft.util.Util.getMillis()));
        });
    }

    public static void extract(ExtractLevelRenderStateEvent event) {
        useWorld(Minecraft.getInstance().level);
        long now = net.minecraft.util.Util.getMillis();
        while (!labels.isEmpty() && now - labels.getFirst().started() >= LIFETIME_MS) labels.removeFirst();
        if (labels.isEmpty()) return;
        try (var collector = event.getLevelRenderer().collectPerFrameGizmos()) {
            for (Label label : labels) {
                float progress = (float) (now - label.started()) / LIFETIME_MS;
                int alpha = (int) (255 * Math.min(1, (1 - progress) * 4));
                int color = (alpha << 24) | (label.missed() ? 0xD6DEEA : 0xFFE09D);
                var text = Component.translatable(label.missed() ? "combat.dndturn.missed" : "combat.dndturn.zero_damage");
                Gizmos.billboardText(text.getString(), label.position().add(0, progress * .6, 0),
                    TextGizmo.Style.forColorAndCentered(color).withScale(.55F));
            }
        }
    }
}
