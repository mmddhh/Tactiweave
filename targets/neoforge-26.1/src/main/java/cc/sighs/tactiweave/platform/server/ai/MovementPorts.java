package cc.sighs.tactiweave.platform.server.ai;
import cc.sighs.tactiweave.domain.encounter.StateView;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import java.util.*;
import net.minecraft.world.entity.Mob;

/** Independent movement compatibility axis. Queries never acquire the execution driver. */
public final class MovementPorts {
    public interface Port {
        boolean matches(Mob actor);
        default boolean flies(Mob actor) { return false; }
        default boolean climbs(Mob actor) { return false; }
        ActionIntent opportunity(LiveActorContext actor, StateView encounter, OperationRecord.Result previous);
        List<GridCell> plan(LiveActorContext actor, StateView encounter, ActionIntent intent,
                            GridCell target, Runnable probeBudget);
        Driver start(Mob actor, GridCell destination);
    }
    /** Bounded native control ownership; no tick/move/travel loop or rule-resource writer. */
    public interface Driver {
        boolean owns(Mob actor);
        boolean done(Mob actor);
        int nextStepBudget(Mob actor);
        void release(Mob actor);
    }
    public record Registration(String id, int priority, Port port) {
        public Registration {
            FactKey.requireId(id); Objects.requireNonNull(port);

        }
    }
    private static final Map<String, Registration> registrations = new LinkedHashMap<>();
    private static boolean frozen;
    private MovementPorts() {}
    public static synchronized void register(Registration value) {
        if (frozen || registrations.size() >= 128 || registrations.putIfAbsent(value.id(), value) != null)
            throw new IllegalStateException("movement registration closed or duplicate");
    }
    public static synchronized void freeze() { frozen = true; }
    public static synchronized Registration find(Mob actor) {
        Registration best = null; boolean conflict = false;
        for (var value : registrations.values()) if (value.port().matches(actor)) {
            if (best == null || value.priority() > best.priority()) { best = value; conflict = false; }
            else if (value.priority() == best.priority()) conflict = true;
        }
        if (conflict) throw new IllegalStateException("MOVEMENT_PORT_CONFLICT");
        return best;
    }
    public static Registration require(Mob actor) {
        return Objects.requireNonNull(find(actor), "MOVEMENT_PORT_UNSUPPORTED");
    }
}
