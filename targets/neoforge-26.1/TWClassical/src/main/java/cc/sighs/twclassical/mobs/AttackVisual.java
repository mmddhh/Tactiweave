package cc.sighs.twclassical.mobs;

import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Snapshot the endpoint before damage can remove the victim. */
public record AttackVisual(int entityId, UUID actor, Kind kind, Vec3 end) implements CustomPacketPayload {
    public enum Kind { MELEE, BOW, CROSSBOW, FIREBALL, VOLLEY, FANGS, SUMMON, BEAM, SONIC, SKULL, BREATH, WINGS, BURST }

    public static final Type<AttackVisual> TYPE = new Type<>(Identifier.fromNamespaceAndPath("twclassical", "attack_visual"));
    private static final StreamCodec<ByteBuf, AttackVisual> CODEC = StreamCodec.of((buf, visual) -> {
        buf.writeInt(visual.entityId());
        buf.writeLong(visual.actor().getMostSignificantBits());
        buf.writeLong(visual.actor().getLeastSignificantBits());
        buf.writeByte(visual.kind().ordinal());
        Vec3.STREAM_CODEC.encode(buf, visual.end());
    }, buf -> new AttackVisual(buf.readInt(), new UUID(buf.readLong(), buf.readLong()),
        Kind.values()[buf.readUnsignedByte()], Vec3.STREAM_CODEC.decode(buf)));

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("twclassical").playToClient(TYPE, CODEC);
    }

    public static void send(LivingEntity body, LivingEntity target, Kind kind) {
        Vec3 endpoint = kind == Kind.FANGS ? target.position() : target.getBoundingBox().getCenter();
        PacketDistributor.sendToPlayersTrackingEntity(body, new AttackVisual(body.getId(), body.getUUID(), kind, endpoint));
    }

    @Override public Type<AttackVisual> type() { return TYPE; }
}
