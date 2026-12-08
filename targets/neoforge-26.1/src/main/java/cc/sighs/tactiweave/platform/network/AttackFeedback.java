package cc.sighs.tactiweave.platform.network;

import cc.sighs.tactiweave.platform.ModIdentity;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record AttackFeedback(int entityId, UUID target, boolean missed) implements CustomPacketPayload {
    public static final Type<AttackFeedback> TYPE = new Type<>(Identifier.fromNamespaceAndPath(ModIdentity.MOD_ID, "attack_feedback"));
    public static final StreamCodec<ByteBuf, AttackFeedback> CODEC = StreamCodec.composite(
        ByteBufCodecs.VAR_INT, AttackFeedback::entityId, UUIDUtil.STREAM_CODEC, AttackFeedback::target,
        ByteBufCodecs.BOOL, AttackFeedback::missed, AttackFeedback::new);

    @Override public Type<AttackFeedback> type() { return TYPE; }
}
