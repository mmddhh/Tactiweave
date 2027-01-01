package cc.sighs.dndturn.platform.server.encounter;
import cc.sighs.dndturn.platform.server.runtime.AuthorityProjection;

import cc.sighs.dndturn.domain.encounter.EncounterAuthority;
import cc.sighs.dndturn.platform.network.EncounterProtocol;
import cc.sighs.dndturn.platform.network.JournalProtocol;
import cc.sighs.dndturn.platform.server.control.ActorControlPolicy;
import cc.sighs.dndturn.platform.server.network.EncounterSender;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Owns connection projections, never membership or rule resources. */
public final class CombatSubscriptions {
    private record Body(boolean paused, boolean movement, boolean controlled, Object connection, Object level, Object player) {}
    private final MinecraftServer server;
    private final EncounterAuthority engine;
    private final UUID generation;
    private final Map<UUID, Body> bodies = new HashMap<>();
    private final Map<UUID, Long> bodySequences = new HashMap<>();
    private final Map<UUID, EncounterProtocol.EncounterState> pendingStates = new HashMap<>();
    private final Map<UUID, JournalProjection> journals = new HashMap<>();

    public CombatSubscriptions(MinecraftServer server, EncounterAuthority engine, UUID generation) {
        this.server = server; this.engine = engine; this.generation = generation;
    }

    public void body(ServerPlayer player, boolean paused, boolean movement) {
        boolean controlled = !ActorControlPolicy.autonomousDecision(AuthorityProjection.actor(player)).allowed();
        Body next = new Body(paused, movement, controlled, player.connection, player.level(), player);
        if (next.equals(bodies.get(player.getUUID()))) return;
        long sequence = bodySequences.merge(player.getUUID(), 1L, Math::addExact);
        try {
            if (EncounterSender.sendBodyState(player, new EncounterProtocol.BodyState(generation, sequence, paused, movement, controlled)))
            {
                bodies.put(player.getUUID(), next);
            }
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Body projection failed for {}; retrying next server tick", player.getUUID(), failure);
        }
    }

    public void retainOnline(Set<UUID> online) {
        bodies.keySet().retainAll(online);
        journals.keySet().retainAll(online);
    }

    public void publish(ServerPlayer player, EncounterProtocol.EncounterState state) {
        UUID viewer = player.getUUID();
        pendingStates.put(viewer, state);
        if (!state.active()) journals.computeIfPresent(viewer, (id, journal) ->
            journal.encounter().equals(state.encounterId()) ? null : journal);
        try {
            if (EncounterSender.sendEncounterState(player, state)) {
                pendingStates.remove(viewer, state);
                if (state.active()) journals.put(viewer, JournalProjection.subscribed(state, journals.get(viewer)));
            }
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Encounter projection failed for {}; queued authoritative resync", player.getUUID(), failure);
        }
    }

    public void flush() {
        for (var entry : Map.copyOf(pendingStates).entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            var state = entry.getValue();
            if (player == null || state.active() && !state.encounterId().equals(engine.encounterOf(entry.getKey())))
                pendingStates.remove(entry.getKey());
            else publish(player, state);
        }
        // Never get ahead of the active state the client actually received. At most one bounded
        // page per viewer and tick, even if multiple state updates were published this tick.
        for (var entry : journals.entrySet()) {
            UUID viewer = entry.getKey();
            var journal = entry.getValue();
            if (journal.cursor() >= journal.limit() || pendingStates.containsKey(viewer)) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(viewer);
            if (player == null || !journal.encounter().equals(engine.encounterOf(viewer))) continue;
            try {
                var page = journal.read(engine, viewer);
                if (page.entries().isEmpty() || EncounterSender.sendJournal(player, new JournalProtocol.Batch(
                        generation, journal.encounter(), journal.session(), page.next().cursor(), page.entries())))
                    entry.setValue(page.next());
            } catch (RuntimeException failure) {
                LogUtils.getLogger().error("Journal projection failed for {}; retaining result cursor", viewer, failure);
            }
        }
    }

    public void leave(UUID player) {
        bodies.remove(player);
        pendingStates.remove(player);
        journals.remove(player);
    }
    public void clear() { bodies.clear(); bodySequences.clear(); pendingStates.clear(); journals.clear(); }
}
