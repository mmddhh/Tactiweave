package cc.sighs.tactiweave.application.inspection;

import cc.sighs.tactiweave.domain.ability.AbilityBinding;
import cc.sighs.tactiweave.domain.ability.AbilityRegistry;
import cc.sighs.tactiweave.domain.actor.ActorPersistentState;
import cc.sighs.tactiweave.domain.actor.ActorSnapshot;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import cc.sighs.tactiweave.domain.actor.NativeActorObservation;
import cc.sighs.tactiweave.domain.actor.StatResolution;
import cc.sighs.tactiweave.domain.ai.AiDefinition;
import cc.sighs.tactiweave.domain.fact.ReadContract;
import java.util.*;

/** Read projections only. Visibility is supplied by a server-authorized observer policy. */
public final class ActorViews {
    private ActorViews() {}
    public record CharacterSheet(ActorSnapshot actor, ActorPersistentState persistent, NativeActorObservation nativeState,
                                 Map<String, StatResolution> derivations, AiDefinition behavior) {
        public CharacterSheet {
            Objects.requireNonNull(actor); Objects.requireNonNull(persistent); Objects.requireNonNull(nativeState);
            derivations = Map.copyOf(derivations);
            if (!actor.actor().equals(nativeState.actor()) || !actor.instance().equals(nativeState.instance())
                    || !actor.revision().capture().equals(nativeState.capture()) || derivations.size() > 128)
                throw new IllegalArgumentException("mixed character sample");
        }
    }
    public record Spell(UUID grant, String ability, int version, String origin, boolean prepared, String unavailable) {}
    public record Spellbook(UUID actor, long revision, List<Spell> learned, List<AbilityBinding> available) {
        public Spellbook { learned = List.copyOf(learned); available = List.copyOf(available); }
    }
    public record Inspection(UUID actor, FactSlice visible) {}
    /** Filtered wire-safe view of trusted facts. */
    public record InspectionView(UUID actor, UUID instance, UUID capture, List<InspectionPolicy.Field> fields, int pages) {
        public InspectionView {
            Objects.requireNonNull(actor); Objects.requireNonNull(instance); Objects.requireNonNull(capture);
            fields = List.copyOf(fields);
            if (pages < 1 || pages > 1024 || fields.size() > 32 || fields.stream().map(InspectionPolicy.Field::id).distinct().count() != fields.size())
                throw new IllegalArgumentException("inspection fields");
        }
    }
    public static Spellbook spellbook(ActorSnapshot snapshot, ActorStates.State state, AbilityRegistry registry) {
        if (snapshot.revision().actorState() != state.revision()) throw new IllegalArgumentException("mixed actor projection");
        var entries = new ArrayList<Spell>();
        state.persistent().grants().values().stream().sorted(Comparator.comparing(ActorPersistentState.Learned::id)).forEach(grant -> {
            boolean prepared = !grant.requiresPreparation() || state.persistent().prepared().contains(grant.id());
            String reason = registry.find(grant.ability(), grant.version()) == null ? "DEFINITION_UNAVAILABLE" : prepared ? "" : "NOT_PREPARED";
            entries.add(new Spell(grant.id(), grant.ability(), grant.version(), grant.origin(), prepared, reason));
        });
        return new Spellbook(snapshot.actor(), state.revision(), entries, snapshot.abilities());
    }
    public static Inspection inspect(ActorSnapshot snapshot, ReadContract authorizedVisibleFacts) {
        return new Inspection(snapshot.actor(), snapshot.facts().restrict(authorizedVisibleFacts));
    }
}
