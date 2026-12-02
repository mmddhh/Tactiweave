package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.fact.ResourceKey;
import cc.sighs.tactiweave.platform.server.character.FailedSaveEvent;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;

final class LegendaryResistance {
    private static final ResourceKey DAY = new ResourceKey("twclassical:legendary_day");
    private static final ResourceKey USED = new ResourceKey("twclassical:legendary_used");
    private LegendaryResistance() {}

    static void onFailure(FailedSaveEvent event) {
        var target = event.target;
        var actor = target.getUUID();
        if (event.resisted() || !event.content.participants().containsKey(actor)) return;
        var definition = event.content.contentFor(actor).mobs().get(BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).toString());
        if (definition == null || definition.legendaryResistance() == 0) return;
        var level = (ServerLevel) target.level();
        var states = ServerRuntime.encounters(level.getServer()).actorStates();
        var operation = UUID.nameUUIDFromBytes((event.operation + "/resist/" + actor + "/" + event.source
            + "/" + event.ability + "/" + event.dc).getBytes(StandardCharsets.UTF_8));
        if (states.receipt(operation) != null) { event.resist(); return; }
        var state = states.state(actor);
        var pools = state.persistent().resources();
        long day = Math.max(0, level.getServer().overworld().getDefaultClockTime()) / 24000;
        double recorded = pools.getOrDefault(DAY.id(), 0.0);
        double spent = pools.getOrDefault(USED.id(), 0.0);
        double used = day > recorded ? 0 : spent;
        if (used >= definition.legendaryResistance()) return;
        states.command(states.context(target), new ActorStates.Command(operation, actor, state.revision(), List.of(
            new ActorStates.Resource(DAY, Math.max(day, recorded) - recorded, !pools.containsKey(DAY.id())),
            new ActorStates.Resource(USED, used + 1 - spent, !pools.containsKey(USED.id()))), event.operation));
        event.resist();
    }
}
