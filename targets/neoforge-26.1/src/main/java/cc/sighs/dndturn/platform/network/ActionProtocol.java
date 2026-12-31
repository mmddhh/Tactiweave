package cc.sighs.dndturn.platform.network;

import cc.sighs.dndturn.domain.ability.GrantEvidence;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.domain.encounter.operation.ExecutionConclusion;
import cc.sighs.dndturn.domain.encounter.operation.OperationRecord;
import cc.sighs.dndturn.domain.spatial.GridCell;
import com.google.gson.Gson;
import io.netty.buffer.ByteBuf;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Bounded value messages; no world objects, costs, damage or trusted actor from C2S. */
public final class ActionProtocol {
    private static final Gson JSON = new Gson();
    private ActionProtocol() {}
    private static <T> StreamCodec<ByteBuf, T> codec(Class<T> type) {
        var text = ByteBufCodecs.stringUtf8(32768);
        return StreamCodec.of((buffer, value) -> text.encode(buffer, JSON.toJson(value)),
            buffer -> Objects.requireNonNull(JSON.fromJson(text.decode(buffer), type)));
    }
    public record PreviewStep(ActionIntent.Point feet, String kind) {
        public PreviewStep { Objects.requireNonNull(feet); if (!java.util.Set.of("WALK", "STEP", "JUMP", "DROP", "SWIM").contains(kind)) throw new IllegalArgumentException("step kind"); }
    }
    public record Candidate(int id, ActionIntent.Point feet) {
        public Candidate { Objects.requireNonNull(feet); if (id < 0 || id >= 256) throw new IllegalArgumentException("candidate"); }
    }
    public record SelectSlot(UUID generation, UUID encounter, UUID selection, long version, long revision,
                             ActionIntent.Hand hand, int slot, int actorId) implements CustomPacketPayload {
        public SelectSlot {
            Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(selection);
            Objects.requireNonNull(hand);
            if (version < 0 || revision < 1 || (hand == ActionIntent.Hand.MAIN_HAND ? slot < 0 || slot > 8 : slot != 40))
                throw new IllegalArgumentException("invalid slot selection");
        }
        public static final Type<SelectSlot> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "select_slot"));
        public static final StreamCodec<ByteBuf, SelectSlot> CODEC = codec(SelectSlot.class);
        public Type<SelectSlot> type() { return TYPE; }
    }

    public record SelectionProof(UUID selection, UUID instance, ActionIntent.Hand hand, ActionIntent.ItemReference item) {
        public SelectionProof {
            Objects.requireNonNull(selection); Objects.requireNonNull(instance);
            Objects.requireNonNull(hand); Objects.requireNonNull(item);
        }
    }

    public record SelectionResult(SelectSlot request, SelectionProof proof, String reason,
                                  ActionFailure.Details failure) implements CustomPacketPayload {
        public SelectionResult {
            Objects.requireNonNull(request); Objects.requireNonNull(reason); Objects.requireNonNull(failure);
            if ((failure.code() == ActionFailure.Code.NONE) != (proof != null)
                    || proof != null && (!proof.selection().equals(request.selection())
                        || proof.item().slot() != request.slot() || proof.hand() != request.hand()))
                throw new IllegalArgumentException("selection result mismatch");
        }
        public static final Type<SelectionResult> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "selection_result"));
        public static final StreamCodec<ByteBuf, SelectionResult> CODEC = codec(SelectionResult.class);
        public Type<SelectionResult> type() { return TYPE; }
    }

    public record Query(UUID generation, UUID encounter, UUID query, ActionIntent.Target target,
                        long version, long revision, SelectionProof proof, int targetId) implements CustomPacketPayload {
        public Query {
            Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(query);
            Objects.requireNonNull(target); Objects.requireNonNull(proof);
            if (version < 0 || revision < 1) throw new IllegalArgumentException("invalid query revision");
        }
        public ActionIntent.Hand hand() { return proof.hand(); }
        public int slot() { return proof.item().slot(); }
        public static final Type<Query> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "behavior_query"));
        public static final StreamCodec<ByteBuf, Query> CODEC = codec(Query.class);
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
    public record Ability(String id, String label, ActionIntent.Capability kind, java.util.Set<ActionIntent.TargetKind> targets, int version, GrantEvidence source) {}
    public record Offer(String label, ActionIntent intent, String reason, boolean approach, ActionFailure.Details failure) {
        public Offer { Objects.requireNonNull(failure); Objects.requireNonNull(label); Objects.requireNonNull(intent); Objects.requireNonNull(reason); }
    }
    public record Options(UUID generation, UUID encounter, UUID query, long version, java.util.List<Offer> offers,
                          String reason, long revision, ActionIntent.ItemReference item, String defaultBehavior, java.util.List<Ability> abilities, String itemName,
                          UUID selection, ActionFailure.Details failure) implements CustomPacketPayload {
        public Options { Objects.requireNonNull(selection); Objects.requireNonNull(failure); abilities = java.util.List.copyOf(abilities); offers = java.util.List.copyOf(offers); Objects.requireNonNull(reason); }
        public static final Type<Options> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "behavior_options"));
        public static final StreamCodec<ByteBuf, Options> CODEC = codec(Options.class);
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
    public record Request(UUID generation, UUID encounter, UUID operation, long version,
                          ActionIntent intent, SelectionProof proof, int actorId, int targetId) implements CustomPacketPayload {
        public Request {
            Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(operation);
            Objects.requireNonNull(intent);
            if (version < 0 || proof == null && intent.capability() != ActionIntent.Capability.MOVE)
                throw new IllegalArgumentException("invalid plan request");
        }
        public static final Type<Request> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "plan_request"));
        public static final StreamCodec<ByteBuf, Request> CODEC = codec(Request.class);
        public Type<Request> type() { return TYPE; }
    }

    public record Cancel(UUID generation, UUID encounter, UUID operation, long version, int actorId) implements CustomPacketPayload {
        public Cancel {
            Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(operation);
            if (version < 0) throw new IllegalArgumentException("invalid cancel revision");
        }
        public static final Type<Cancel> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "plan_cancel"));
        public static final StreamCodec<ByteBuf, Cancel> CODEC = codec(Cancel.class);
        public Type<Cancel> type() { return TYPE; }
    }
    public record Projection(UUID generation, UUID encounter, UUID operation, long sequence,
                             GridCell waypoint, boolean running, String reason, OperationRecord.Outcome outcome, long version,
                             ExecutionConclusion conclusion, ActionFailure.Details failure, java.util.List<PreviewStep> route, int cursor) implements CustomPacketPayload {
        public static Projection terminal(UUID generation, long sequence, OperationRecord.Result result) {
            if (!result.terminal() || result.snapshot().kind() != OperationRecord.Kind.PLAN) throw new IllegalArgumentException("terminal plan required");
            return new Projection(generation,result.snapshot().encounterId(),result.snapshot().operationId(),sequence,null,false,result.reason(),result.outcome(),result.publishedVersion(),result.conclusion(),result.failure(),java.util.List.of(),0);
        }
        public Projection {
            route = java.util.List.copyOf(route);
            if (route.size() > 128 || cursor < 0 || cursor > route.size()) throw new IllegalArgumentException("route bounds");
            Objects.requireNonNull(failure);
            Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(operation);
            Objects.requireNonNull(reason);
            if (sequence < 0 || version < 0 || !running && waypoint != null || running && outcome != null || !running && outcome == null) throw new IllegalArgumentException("plan projection");
            if (conclusion != null && (running || conclusion.outcome() != outcome)) throw new IllegalArgumentException("projection conclusion");
        }
        public static final Type<Projection> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "plan_state"));
        // Bounded Gson record codec includes conclusion and invokes its validating canonical constructor.
        public static final StreamCodec<ByteBuf, Projection> CODEC = codec(Projection.class);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
}
