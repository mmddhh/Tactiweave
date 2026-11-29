package cc.sighs.tactiweave.platform.server.inspection;

import cc.sighs.tactiweave.domain.encounter.EncounterPhase;
import cc.sighs.tactiweave.platform.network.InspectionProtocol;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/** Server-lifetime read service; budgets contain values only, never connection or entity references. */
public final class InspectionService {
    private record Budget(long start, int used) {}
    private final cc.sighs.tactiweave.domain.encounter.EncounterAuthority engine;
    private final cc.sighs.tactiweave.platform.server.actor.ActorStateAuthority actors;
    private final UUID generation;
    private final java.util.function.LongSupplier clock;
    private final java.util.function.BiFunction<UUID, UUID, List<cc.sighs.tactiweave.domain.ability.ProcessState>> processes;
    private final Map<UUID, Budget> budgets = new HashMap<>();
    private long tick = -1;
    private int captures;
    public InspectionService(cc.sighs.tactiweave.domain.encounter.EncounterAuthority engine,
            cc.sighs.tactiweave.platform.server.actor.ActorStateAuthority actors, UUID generation,
            java.util.function.LongSupplier clock,
            java.util.function.BiFunction<UUID, UUID, List<cc.sighs.tactiweave.domain.ability.ProcessState>> processes) {
        this.engine = engine; this.actors = actors; this.generation = generation; this.clock = clock; this.processes = processes;
    }

    public InspectionProtocol.Reply query(ServerPlayer observer, InspectionProtocol.Query query) {
        var server = observer.level().getServer();
        if (!server.isSameThread()) throw new IllegalStateException("inspection server thread required");
        if (server.getPlayerList().getPlayer(observer.getUUID()) != observer || observer.hasDisconnected()
                || !observer.isAlive() || observer.isSpectator()) return reject(query, InspectionProtocol.Status.UNAVAILABLE);
        long now = clock.getAsLong();
        if (tick != now) {
            tick = now; captures = 0;
            budgets.entrySet().removeIf(e -> now - e.getValue().start() >= 20);
        }
        var budget = budgets.getOrDefault(observer.getUUID(), new Budget(now, 0));
        if (budget.used() >= 4 || captures >= 32) return reject(query, InspectionProtocol.Status.RATE_LIMITED);
        budgets.put(observer.getUUID(), new Budget(budget.start(), budget.used() + 1));
        captures++;
        if (!generation.equals(query.generation()) || !query.encounter().equals(engine.encounterOf(observer.getUUID())))
            return reject(query, InspectionProtocol.Status.STALE_SESSION);
        if (!query.encounter().equals(engine.encounterOf(query.target()))) return reject(query, InspectionProtocol.Status.UNAVAILABLE);
        try {
            var state = engine.stateView(query.encounter());
            if (state.phase() == EncounterPhase.ENDED) return reject(query, InspectionProtocol.Status.STALE_SESSION);
            var target = observer.level().getEntity(query.target());
            if (!(target instanceof LivingEntity living) || !living.isAlive() || living.isRemoved()
                    || !state.members().containsKey(query.target())) return reject(query, InspectionProtocol.Status.UNAVAILABLE);
            if (living != observer && (living.isInvisibleTo(observer) || !loadedSight(observer, living)
                    || !observer.hasLineOfSight(living))) return reject(query, InspectionProtocol.Status.UNAVAILABLE);
            cc.sighs.tactiweave.application.inspection.ActorViews.InspectionView view;
            if (living == observer) {
                var sheet = actors.character(actors.context(living));
                var hostile = state.members().keySet().stream().filter(id -> engine.isHostile(state.id(), query.target(), id)
                        || engine.isHostile(state.id(), id, query.target())).sorted().toList();
                var active = query.section() == cc.sighs.tactiweave.application.inspection.CharacterProjection.Section.ENCOUNTER
                        ? processes.apply(query.target(), sheet.actor().instance()) : List.<cc.sighs.tactiweave.domain.ability.ProcessState>of();
                var context = new cc.sighs.tactiweave.application.inspection.CharacterProjection.CombatContext(state, hostile, active,
                        engine.pendingActionDebt(state.id(), query.target()), engine.movementTicksPerTurn(state.id()), engine.environmentTicks(state.id()));
                view = cc.sighs.tactiweave.application.inspection.CharacterProjection.project(sheet, observer.getUUID(), context, query.section(), query.page());
            } else {
                if (query.section() != cc.sighs.tactiweave.application.inspection.CharacterProjection.Section.OVERVIEW || query.page() != 0)
                    return reject(query, InspectionProtocol.Status.UNAVAILABLE);
                view = actors.inspect(actors.context(observer), actors.context(living), state);
            }
            actors.context(living).verifyCurrent();
            if (!state.equals(engine.stateView(query.encounter()))
                    || !query.encounter().equals(engine.encounterOf(query.target()))
                    || !query.encounter().equals(engine.encounterOf(observer.getUUID())))
                return reject(query, InspectionProtocol.Status.STALE_SESSION);
            return new InspectionProtocol.Reply(query, InspectionProtocol.Status.OK, view);
        } catch (RuntimeException unavailable) {
            // Never forward provider exceptions, hidden fact names or rule quarantine details.
            return reject(query, InspectionProtocol.Status.UNAVAILABLE);
        }
    }
    private static InspectionProtocol.Reply reject(InspectionProtocol.Query query, InspectionProtocol.Status status) {
        return new InspectionProtocol.Reply(query, status, null);
    }
    /** Vanilla sight is bounded to 128 blocks; preflight its chunk envelope without loading anything. */
    private static boolean loadedSight(ServerPlayer observer, LivingEntity target) {
        if (observer.getEyePosition().distanceToSqr(target.getEyePosition()) > 128 * 128) return false;
        // BlockGetter expands ray endpoints slightly; include their boundary neighbors.
        int minX = (int)Math.floor(Math.min(observer.getX(), target.getX()) - 0.001) >> 4;
        int maxX = (int)Math.floor(Math.max(observer.getX(), target.getX()) + 0.001) >> 4;
        int minZ = (int)Math.floor(Math.min(observer.getZ(), target.getZ()) - 0.001) >> 4;
        int maxZ = (int)Math.floor(Math.max(observer.getZ(), target.getZ()) + 0.001) >> 4;
        for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++)
            if (observer.level().getChunkSource().getChunkNow(x, z) == null) return false;
        return true;
    }
}
