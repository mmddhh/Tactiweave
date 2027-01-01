package cc.sighs.dndturn.platform.network;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.DamageTrace;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.resolution.CombatRules;
import cc.sighs.dndturn.platform.ModIdentity;
import com.google.gson.Gson;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Read-only encounter history. No item proofs, equipment snapshots, positions or execution permits. */
public final class JournalProtocol {
    private JournalProtocol() {}

    public static final int PAGE_SIZE = 16;
    private static final Gson JSON = new Gson();
    private static final StreamCodec<ByteBuf, String> TEXT = ByteBufCodecs.stringUtf8(65_536);

    public record Segment(DamageType type, int rolled, int applied, boolean immune, boolean resisted, boolean vulnerable) {
        public Segment {
            Objects.requireNonNull(type);
            if (rolled < 0 || applied < 0) throw new IllegalArgumentException("invalid damage segment");
        }
    }

    public record Hit(CombatRules.RollMode rollMode, int firstDie, int secondDie, int selectedDie, int rollTotal,
                      int targetArmorClass, boolean hit, boolean critical, int tacticalDamage, float absorptionLoss,
                      DamageTrace.Stage stage, DamagePacket.Save save, List<Segment> segments,
                      float shieldBlockedContribution, int toughnessReduction) {
        public Hit {
            Objects.requireNonNull(rollMode);
            Objects.requireNonNull(stage);
            segments = List.copyOf(segments);
            if (segments.size() > 8 || firstDie < 0 || firstDie > 20 || secondDie < 0 || secondDie > 20
                || selectedDie < 0 || selectedDie > 20 || targetArmorClass < 0 || tacticalDamage < 0
                || toughnessReduction < 0 || !Float.isFinite(absorptionLoss) || absorptionLoss < 0
                || !Float.isFinite(shieldBlockedContribution) || shieldBlockedContribution < 0)
                throw new IllegalArgumentException("invalid hit projection");
        }
    }

    /** A negative movement cost denotes a replay that started partway through this move. */
    public record Entry(UUID operationId, UUID actor, UUID target, OperationRecord.Kind kind, String behavior,
                        OperationRecord.Outcome outcome, String reason, ActionFailure.Code code,
                        ActionFailure.Retry retry, int movementTicks, float damage, Hit hit, String action) {
        public Entry {
            Objects.requireNonNull(operationId);
            Objects.requireNonNull(actor);
            Objects.requireNonNull(kind);
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(code);
            Objects.requireNonNull(retry);
            if (outcome == OperationRecord.Outcome.ACCEPTED || behavior.length() > 128 || action.length() > 128
                || reason.length() > 160 || movementTicks < -1 || !Float.isFinite(damage) || damage < 0)
                throw new IllegalArgumentException("invalid journal entry");
        }
    }

    /** nextIndex counts underlying results, including filtered steps. Empty pages need no packet. */
    public record Batch(UUID generation, UUID encounterId, long sessionSequence, int nextIndex,
                        List<Entry> entries) implements CustomPacketPayload {
        public Batch {
            Objects.requireNonNull(generation);
            Objects.requireNonNull(encounterId);
            entries = List.copyOf(entries);
            if (sessionSequence < 0 || entries.isEmpty() || entries.size() > PAGE_SIZE || nextIndex < entries.size())
                throw new IllegalArgumentException("invalid journal page");
        }
        public static final Type<Batch> TYPE = new Type<>(Identifier.fromNamespaceAndPath(ModIdentity.MOD_ID, "journal"));
        public static final StreamCodec<ByteBuf, Batch> CODEC = StreamCodec.of(
            (buffer, batch) -> TEXT.encode(buffer, JSON.toJson(batch)),
            buffer -> Objects.requireNonNull(JSON.fromJson(TEXT.decode(buffer), Batch.class)));
        @Override public Type<Batch> type() { return TYPE; }
    }
}
