package cc.sighs.tactiweave.domain.actor;

import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.*;

/** Actor-owned values, independent of native health and Encounter balances. */
public record ActorPersistentState(Map<UUID, Learned> grants, Set<UUID> prepared, Map<String, Double> resources,
                                   CharacterState character, Map<UUID, Map<String, Integer>> resourceHolds) {
    public ActorPersistentState(Map<UUID, Learned> grants, Set<UUID> prepared, Map<String, Double> resources, CharacterState character) {
        this(grants, prepared, resources, character, Map.of());
    }
    public record Learned(UUID id, String ability, int version, String origin, boolean requiresPreparation, long revision) {
        public Learned {
            Objects.requireNonNull(id); FactKey.requireId(ability); FactKey.requireId(origin);
            if (version < 1 || revision < 1) throw new IllegalArgumentException("ability version");
        }
    }
    public ActorPersistentState(Map<UUID, Learned> grants, Set<UUID> prepared, Map<String, Double> resources) {
        this(grants, prepared, resources, CharacterState.empty());
    }
    public ActorPersistentState {
        grants = Map.copyOf(grants); prepared = Set.copyOf(prepared); resources = Map.copyOf(resources);
        if (resourceHolds == null) resourceHolds = Map.of();
        if (resourceHolds.size() > 64) throw new IllegalArgumentException("resource reservation capacity");
        resourceHolds = resourceHolds.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                Map.Entry::getKey, e -> PoolCosts.amounts(e.getValue())));
        if (character == null) character = CharacterState.empty();
        if (grants.size() > 256 || resources.size() > 128 || !grants.keySet().containsAll(prepared))
            throw new IllegalArgumentException("actor state bounds or unknown prepared grant");
        grants.forEach((id, grant) -> { if (!id.equals(grant.id())) throw new IllegalArgumentException("grant identity"); });
        resources.forEach((id, value) -> {
            FactKey.requireId(id);
            if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("resource value");
        });
    }
    public static ActorPersistentState empty() {
        return new ActorPersistentState(Map.of(), Set.of(), Map.of());
    }
}
