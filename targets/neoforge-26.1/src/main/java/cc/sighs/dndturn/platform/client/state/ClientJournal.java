package cc.sighs.dndturn.platform.client.state;

import cc.sighs.dndturn.domain.encounter.operation.ActionFailure;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import cc.sighs.dndturn.platform.network.JournalProtocol;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** Session-scoped, read-only receipts. A history cursor counts server records, including filtered steps. */
public final class ClientJournal {
    public record Line(UUID id, UUID actor, UUID target, boolean combat, String style, String summary, String detail) {}

    private static final LinkedHashMap<UUID, String> names = new LinkedHashMap<>();
    private static final java.util.regex.Pattern CONTROL = java.util.regex.Pattern.compile("\\p{Cntrl}");
    private static final LinkedHashMap<UUID, Line> history = new LinkedHashMap<>();
    private static List<Line> newest = List.of();
    private static int cursor;

    private ClientJournal() {}

    static void reset() {
        cursor = 0;
        history.clear();
        names.clear();
        newest = List.of();
    }

    static void observe(EncounterProtocol.EncounterState state) {
        // Retain recently departed participants so a killing blow can still name its victim.
        for (var member : state.members()) {
            var name = member.name();
            if (!name.isBlank() && !name.equals(names.get(member.id())) && !name.equals(member.id().toString()))
                names.putLast(member.id(), CONTROL.matcher(name).replaceAll(" ").strip());
        }
        while (names.size() > 512) names.pollFirstEntry();
    }

    public static List<Line> lines() { return newest; }

    public static void accept(JournalProtocol.Batch batch, UUID viewer) {
        var state = ClientCombatState.encounter();
        if (state == null || !state.generation().equals(batch.generation())
                || !state.encounterId().equals(batch.encounterId()) || state.sessionSequence() != batch.sessionSequence()
                || batch.nextIndex() <= cursor || batch.nextIndex() > state.resultCount()) return;
        cursor = batch.nextIndex();
        for (var entry : batch.entries()) {
            if (history.containsKey(entry.operationId())) continue;
            history.put(entry.operationId(), JournalText.format(entry, name(entry.actor(), viewer),
                entry.target() == null ? "" : name(entry.target(), viewer)));
        }
        if (!batch.entries().isEmpty()) publish();
    }

    private static String name(UUID id, UUID viewer) {
        if (id.equals(viewer)) return "你";
        return names.getOrDefault(id, "未知单位");
    }

    // Rejected requests may be answered before admission and never enter the server history.
    public static void rejected(UUID operation, UUID viewer, String action, ActionFailure.Code code,
                                ActionFailure.Retry retry, String reason) {
        if (ClientCombatState.encounter() == null || history.containsKey(operation)) return;
        history.put(operation, new Line(operation, viewer, null, false, "warning", action + " · 请求被拒绝",
            JournalText.failure(code, retry, reason)));
        publish();
    }

    private static void publish() {
        while (history.size() > 120) history.pollFirstEntry();
        newest = List.copyOf(history.reversed().values());
    }
}
