package cc.sighs.dndturn.platform.network;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.domain.character.CharacterCreation.Choice;
import java.util.UUID;
import java.util.List;
import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Bounded creation-screen wire schema. The server validates every submitted value again. */
public final class CharacterProtocol {
    private CharacterProtocol() {}

    public record Page(UUID generation, long expectedActorRevision, String contentRevision, UUID selectionId) {
        static Page read(RegistryFriendlyByteBuf b) {
            return new Page(b.readUUID(), b.readVarLong(), b.readUtf(128), b.readUUID());
        }
        void write(RegistryFriendlyByteBuf b) {
            b.writeUUID(generation).writeVarLong(expectedActorRevision).writeUtf(contentRevision, 128).writeUUID(selectionId);
        }
    }

    public sealed interface Intent permits Create, Improve, Specialize {}
    public record Create(Choice choice) implements Intent {}
    public record Improve(List<Ability> abilities) implements Intent {
        public Improve { abilities = List.copyOf(abilities); }
    }
    public record Specialize(String id) implements Intent {}

    public record Submit(Page page, UUID operationId, Intent intent) implements CustomPacketPayload {
        public static final Type<Submit> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_submit"));
        public Type<Submit> type() { return TYPE; }
        public static final StreamCodec<RegistryFriendlyByteBuf, Submit> CODEC = StreamCodec.of((b, value) -> {
            value.page.write(b);
            b.writeUUID(value.operationId);
            switch (value.intent) {
                case Create(var choice) -> {
                    b.writeByte(0);
                    b.writeUtf(choice.classId(), 128).writeUtf(choice.raceId(), 128)
                            .writeUtf(choice.subrace(), 128).writeUtf(choice.subclass(), 128);
                    for (var ability : Ability.values()) b.writeByte(choice.bought().score(ability));
                    writePicks(b, choice.picks());
                    b.writeVarInt(choice.kit());
                }
                case Improve(var abilities) -> { b.writeByte(1); writePicks(b, abilities); }
                case Specialize(var id) -> { b.writeByte(2); b.writeUtf(id, 128); }
            }
        }, b -> new Submit(Page.read(b), b.readUUID(), switch (b.readUnsignedByte()) {
            case 0 -> new Create(new Choice(b.readUtf(128), b.readUtf(128), b.readUtf(128), b.readUtf(128),
                    new AbilityScores(b.readByte(), b.readByte(), b.readByte(), b.readByte(), b.readByte(), b.readByte()),
                    readPicks(b, 6), b.readVarInt()));
            case 1 -> new Improve(readPicks(b, 2));
            case 2 -> new Specialize(b.readUtf(128));
            default -> throw new IllegalArgumentException("character intent");
        }));
        private static void writePicks(RegistryFriendlyByteBuf b, List<Ability> picks) {
            b.writeByte(picks.size());
            picks.forEach(b::writeEnum);
        }
        private static List<Ability> readPicks(RegistryFriendlyByteBuf b, int limit) {
            int n = b.readUnsignedByte();
            if (n == 0 || n > limit) throw new IllegalArgumentException("ability count");
            var picks = new java.util.ArrayList<Ability>(n);
            for (int i = 0; i < n; i++) picks.add(b.readEnum(Ability.class));
            return picks;
        }
    }

    public record Open(Page page, String options) implements CustomPacketPayload {
        public static final int LIMIT = 32768;
        public Open {
            java.util.Objects.requireNonNull(page);
            if (options.isBlank() || options.length() > LIMIT) throw new IllegalArgumentException("creation options");
        }
        public static final Type<Open> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_open"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Open> CODEC = StreamCodec.of(
            (buffer, value) -> { value.page.write(buffer); buffer.writeUtf(value.options(), LIMIT); },
            buffer -> new Open(Page.read(buffer), buffer.readUtf(LIMIT)));
        public Type<Open> type() { return TYPE; }
    }

    /** Client request for whichever character page is appropriate. */
    public record RequestUi() implements CustomPacketPayload {
        public static final Type<RequestUi> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_request_ui"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestUi> CODEC = StreamCodec.of(
            (buffer, value) -> {}, buffer -> new RequestUi());
        public Type<RequestUi> type() { return TYPE; }
    }

    /** Server-built sheet payload consumed by the classes page's sheet mode. */
    public record Sheet(String json) implements CustomPacketPayload {
        public Sheet {
            Objects.requireNonNull(json);
            if (json.isEmpty() || json.length() > 32767) throw new IllegalArgumentException("character sheet bound");
        }
        public static final Type<Sheet> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_sheet"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Sheet> CODEC = StreamCodec.of(
            (buffer, value) -> buffer.writeUtf(value.json(), 32767), buffer -> new Sheet(buffer.readUtf(32767)));
        public Type<Sheet> type() { return TYPE; }
    }

    /** Action button selected on the sheet page. */
    public record SheetAction(String action) implements CustomPacketPayload {
        public SheetAction {
            Objects.requireNonNull(action);
            if (!action.equals("asi") && !action.equals("subclass")) throw new IllegalArgumentException("sheet action");
        }
        public static final Type<SheetAction> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_sheet_action"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SheetAction> CODEC = StreamCodec.of(
            (buffer, value) -> buffer.writeUtf(value.action(), 16), buffer -> new SheetAction(buffer.readUtf(16)));
        public Type<SheetAction> type() { return TYPE; }
    }

    /** Server-opened ASI page data. */
    public record AsiOpen(Page page, String json) implements CustomPacketPayload {
        public AsiOpen {
            Objects.requireNonNull(json);
            if (json.isEmpty() || json.length() > 16384) throw new IllegalArgumentException("ASI page bound");
        }
        public static final Type<AsiOpen> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_asi_open"));
        public static final StreamCodec<RegistryFriendlyByteBuf, AsiOpen> CODEC = StreamCodec.of(
            (buffer, value) -> { value.page.write(buffer); buffer.writeUtf(value.json(), 16384); },
            buffer -> new AsiOpen(Page.read(buffer), buffer.readUtf(16384)));
        public Type<AsiOpen> type() { return TYPE; }
    }

    /** ASI page selection payload. */
    /** Server-opened subclass choice data. */
    public record SubclassOpen(Page page, String json) implements CustomPacketPayload {
        public SubclassOpen {
            Objects.requireNonNull(json);
            if (json.isEmpty() || json.length() > 16384) throw new IllegalArgumentException("subclass page bound");
        }
        public static final Type<SubclassOpen> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_subclass_open"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SubclassOpen> CODEC = StreamCodec.of(
            (buffer, value) -> { value.page.write(buffer); buffer.writeUtf(value.json(), 16384); },
            buffer -> new SubclassOpen(Page.read(buffer), buffer.readUtf(16384)));
        public Type<SubclassOpen> type() { return TYPE; }
    }

    public record Reply(Page page, UUID operationId, String result, long actorRevision, String sheet)
            implements CustomPacketPayload {
        public static final Type<Reply> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dndturn", "character_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of((b, value) -> {
            value.page.write(b);
            b.writeUUID(value.operationId).writeUtf(value.result, 64).writeVarLong(value.actorRevision).writeUtf(value.sheet, 32767);
        }, b -> new Reply(Page.read(b), b.readUUID(), b.readUtf(64), b.readVarLong(), b.readUtf(32767)));
        public Type<Reply> type() { return TYPE; }
    }
}
