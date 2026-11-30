package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.actor.PoolCosts;
import cc.sighs.tactiweave.domain.character.ClassEconomy;
import cc.sighs.tactiweave.domain.character.RulesCatalog;
import cc.sighs.tactiweave.platform.server.actor.ActorStateAuthority;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;

/** Access to class pools always resolves the actor's current or encounter-bound content. */
public final class CharacterResources {
    private final ServerPlayer player;
    private final ActorStateAuthority actors;
    private final RulesCatalog catalog;
    private final cc.sighs.tactiweave.domain.character.CharacterState character;

    public CharacterResources(ServerPlayer player) {
        this.player = player;
        var server = player.level().getServer();
        var runtime = ServerRuntime.encounters(server);
        actors = runtime.actorStates();
        var encounter = runtime.encounterOf(player.getUUID());
        var binding = encounter == null ? null : runtime.contentCache().find(encounter);
        if (encounter != null && binding == null) throw new IllegalStateException("encounter resource catalog unavailable");
        catalog = binding == null ? ServerRuntime.content(server).current() : binding.contentFor(player.getUUID());
        character = binding == null ? actors.state(player.getUUID()).persistent().character() : binding.require(player.getUUID()).character();
    }

    public record Pool(int capacity, int available, int expended, int rank, int shortRecovery, int longRecovery) {}
    public Map<String, Pool> pools() {
        var state = actors.state(player.getUUID()).persistent();
        if (!character.created()) return Map.of();
        var progress = character.progression();
        ClassEconomy rules = catalog.defaults().classes().get(progress.classId());
        if (rules == null) return Map.of();
        var result = new TreeMap<String, Pool>();
        int level = progress.level();
        rules.pools().forEach((id, rule) -> {
            int capacity = rule.at(level, character.abilities());
            if (capacity > 0) result.put(id, new Pool(capacity,
                    PoolCosts.available(state.resources(), state.resourceHolds(), id, capacity),
                    PoolCosts.expended(state.resources(), id), rule.ranks().isEmpty() ? 0 : rule.ranks().get(level - 1),
                    rule.recovery(false, level, capacity), rule.recovery(true, level, capacity)));
        });
        return result;
    }

    public UUID reserve(Map<String, Integer> costs) {
        return reserve(UUID.randomUUID(), costs);
    }

    public UUID reserve(UUID id, Map<String, Integer> costs) {
        var limits = new LinkedHashMap<String, Integer>();
        var available = pools();
        for (String key : costs.keySet()) {
            var pool = available.get(key);
            if (pool == null) throw new IllegalArgumentException("unknown character resource: " + key);
            limits.put(key, pool.capacity());
        }
        command(reservationId(id), List.of(new ActorStates.ReserveCosts(id, costs, limits)));
        return id;
    }

    public Set<UUID> reservations() { return actors.state(player.getUUID()).persistent().resourceHolds().keySet(); }
    public static UUID reservationId(UUID id) {
        return UUID.nameUUIDFromBytes((id + "/reserve").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    public static UUID settlementId(UUID id) {
        return UUID.nameUUIDFromBytes((id + "/settle").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    public void settle(UUID id, boolean confirm) {
        command(settlementId(id),
                List.of(new ActorStates.SettleCosts(id, confirm)));
    }
    /** A trusted provider selects the trigger and amounts. Actor state settles the complete exchange atomically. */
    public void recover(UUID operation, Map<String, Integer> amounts, Map<String, Integer> costs) {
        var rules = pools();
        // A rest with only healing still needs an actor-side acceptance receipt.
        var recovery = amounts.isEmpty() && costs.isEmpty() ? Map.<String, Integer>of() : PoolCosts.amounts(amounts);
        for (var entry : recovery.entrySet()) {
            var pool = rules.get(entry.getKey());
            if (pool == null || entry.getValue() > pool.capacity()) throw new IllegalArgumentException("invalid recovery amount");
        }
        var changes = new ArrayList<ActorStates.Change>();
        if (!costs.isEmpty()) {
            var limits = new LinkedHashMap<String, Integer>();
            for (String key : costs.keySet()) {
                if (!rules.containsKey(key)) throw new IllegalArgumentException("unknown recovery cost");
                limits.put(key, rules.get(key).capacity());
            }
            changes.add(new ActorStates.ReserveCosts(operation, costs, limits));
            changes.add(new ActorStates.SettleCosts(operation, true));
        }
        if (!recovery.isEmpty()) changes.add(new ActorStates.RecoverPools(recovery));
        command(operation, changes);
    }
    private void command(UUID id, List<ActorStates.Change> changes) {
        var previous = actors.receipt(id);
        if (previous != null) {
            if (!previous.command().actor().equals(player.getUUID()) || !previous.command().changes().equals(changes))
                throw new IllegalStateException("resource operation conflict");
            return;
        }
        var state = actors.state(player.getUUID());
        actors.command(actors.context(player), new ActorStates.Command(id, player.getUUID(), state.revision(), changes, null));
    }
}
