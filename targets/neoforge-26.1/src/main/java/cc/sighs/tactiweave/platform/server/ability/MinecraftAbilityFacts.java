package cc.sighs.tactiweave.platform.server.ability;
import cc.sighs.tactiweave.domain.encounter.StateView;

import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.domain.fact.ReadContract;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.fact.MinecraftFactProviders;
import java.util.*;
import net.minecraft.world.phys.Vec3;

/** Read-only native compatibility capture, independent of executor registration and rule definitions. */
public interface MinecraftAbilityFacts {
    /** Explicit opt-in: the adapter must evaluate facet geometry, target facts and reach. */
    default boolean supportsPersistentSource() { return false; }
    default boolean discoversNativeSources() { return true; }
    default boolean supportsBodyFacet() { return false; }
    GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand);
    default List<GrantEvidence> sources(LiveActorContext actor) {
        var values = new LinkedHashSet<GrantEvidence>();
        var natural = source(actor, null);
        if (natural != null) values.add(natural);
        for (var hand : ActionIntent.Hand.values()) {
            var value = source(actor, hand);
            if (value != null) values.add(value);
        }
        return List.copyOf(values);
    }
    default List<GrantEvidence> checkedSources(LiveActorContext actor) {
        actor.verifyCurrent();
        var values = sources(actor).stream().map(source -> cc.sighs.tactiweave.platform.server.actor.ActorEquipment.bind(actor, source)).toList();
        if (values.size() > cc.sighs.tactiweave.domain.mob.MobDefinition.MAX_ACTIONS || new HashSet<>(values).size() != values.size())
            throw new IllegalStateException("grant enumeration exceeds contract");
        return values;
    }
    String unavailable(LiveActorContext actor, ActionIntent intent, StateView state);
    boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet);
    /** Planning may choose an interior position to accommodate native arrival tolerance; execution keeps the rule range. */
    default boolean canPlanExecutionFrom(LiveActorContext actor, ActionIntent intent, Vec3 feet) { return canExecute(actor, intent, feet); }
    default cc.sighs.tactiweave.platform.spatial.AimGeometry.Aim proposedAim(LiveActorContext actor, ActionIntent intent) { return null; }
    default int approachRadius() { return 4; }
    default cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry entityGeometry(LiveActorContext actor) { return null; }
    /** Additional declared native/world reads; uninstalled providers remain explicitly unsupported. */
    default FactSlice captureAdditional(LiveActorContext actor, ActionIntent intent,
            StateView state, ReadContract reads) {
        return MinecraftFactProviders.capture(actor, reads);
    }
}
