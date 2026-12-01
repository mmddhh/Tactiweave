package cc.sighs.tactiweave.platform.server.action;
import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.tactiweave.platform.spatial.MinecraftCoordinates;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.observation.ItemStackFingerprint;
import cc.sighs.tactiweave.platform.projection.PresentationIdentity;
import cc.sighs.tactiweave.platform.server.actor.ActorEquipment;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.LivingEntity;

/** Bounded samples on the server thread; unavailable targets are not synthesized as unchanged. */
final class AbilityObservations {
    private AbilityObservations() {}
    static AbilityCheckpoint.Sample capture(LiveActorContext actor, ActionIntent intent, List<GridCell> footprint, Set<Integer> slots) {
        actor.verifyCurrent();
        var items = new ArrayList<AbilityCheckpoint.Item>();
        if (!slots.isEmpty()) {
            for (int slot : new TreeSet<>(slots)) {
                var stack = ActorEquipment.read(actor, slot);
                items.add(new AbilityCheckpoint.Item(slot, BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    stack.getCount(), stack.getDamageValue(), ItemStackFingerprint.revision(actor.body(), stack)));
            }
        }
        var blocks = new ArrayList<AbilityCheckpoint.Block>();
        for (var cell : footprint) {
            var pos = MinecraftCoordinates.pos(cell);
            if (!LoadedChunks.contains(actor.level(), pos)) throw new IllegalStateException("observation footprint unloaded");
            blocks.add(new AbilityCheckpoint.Block(cell, actor.level().getBlockState(pos).toString()));
        }
        var bodies = new ArrayList<AbilityCheckpoint.Body>();
        bodies.add(body(actor.body()));
        if (intent.target().entity() != null && !intent.target().entity().equals(actor.body().getUUID())) {
            var entity=actor.level().getEntity(intent.target().entity());
            if (entity instanceof LivingEntity target) bodies.add(body(target));
            else if (!intent.behaviorId().equals("dndturn:reel"))
                throw new IllegalStateException("observation target unavailable");
        }
        return new AbilityCheckpoint.Sample(items, blocks, bodies);
    }
    private static AbilityCheckpoint.Body body(LivingEntity entity) {
        return new AbilityCheckpoint.Body(entity.getUUID(), ((PresentationIdentity)entity).tactiweave$presentationInstance(),
            entity.getX(), entity.getY(), entity.getZ(), entity.getHealth(), entity.getAbsorptionAmount());
    }
}
