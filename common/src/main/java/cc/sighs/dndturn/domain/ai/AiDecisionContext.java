package cc.sighs.dndturn.domain.ai;

import cc.sighs.dndturn.domain.ability.AbilityBinding;
import cc.sighs.dndturn.domain.action.ActionIntent;
import cc.sighs.dndturn.domain.actor.ActorSnapshot;
import cc.sighs.dndturn.domain.encounter.EncounterPhase;
import java.util.*;

/** One bounded pure-value planning input, separated by evidence owner. */
public record AiDecisionContext(ActorSnapshot actor, AiDefinition definition, EncounterPhase phase,
        boolean actionAvailable, String dimension, PerceptionSnapshot perception, Set<UUID> hostile,
        List<Option> options, ActionIntent movementOpportunity, AiRuntimeState runtime,
        cc.sighs.dndturn.domain.mob.MobDefinition mob, Set<String> depleted) {
    public record Option(UUID target, AbilityBinding binding, boolean available, Set<AiAffordance> semantics,
                         ActionIntent intent, boolean approach, int areaBenefit) {
        public Option { Objects.requireNonNull(target); Objects.requireNonNull(binding); semantics = Set.copyOf(semantics);
            if (areaBenefit < -64 || areaBenefit > 32) throw new IllegalArgumentException("area estimate bound");
            if (available && (intent == null || intent.target().kind() != ActionIntent.TargetKind.SELF && !target.equals(intent.target().entity())
                    || !binding.source().equals(intent.source()) || !binding.id().equals(intent.behaviorId())
                    || binding.version() != intent.behaviorVersion()))
                throw new IllegalArgumentException("candidate grant mismatch"); }
    }
    public AiDecisionContext {
        Objects.requireNonNull(actor); Objects.requireNonNull(definition); Objects.requireNonNull(phase);
        Objects.requireNonNull(runtime);
        depleted = Set.copyOf(depleted);
        if (!actor.actor().equals(runtime.actor()) || !actor.instance().equals(runtime.instance()))
            throw new IllegalArgumentException("AI runtime instance");
        Objects.requireNonNull(dimension); Objects.requireNonNull(perception);
        hostile = Set.copyOf(hostile); options = List.copyOf(options);
        if (options.size() > 65536) throw new IllegalArgumentException("AI option bound");
        if (options.stream().anyMatch(o -> !actor.abilities().contains(o.binding())
                || o.intent() != null && o.intent().target().kind() == ActionIntent.TargetKind.SELF
                    && !actor.actor().equals(o.target()))) throw new IllegalArgumentException("unbound AI option");
        if (movementOpportunity != null && movementOpportunity.capability() != ActionIntent.Capability.MOVE)
            throw new IllegalArgumentException("movement opportunity");
    }
}
