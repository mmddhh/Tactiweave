package cc.sighs.tactiweave.domain.actor;

import cc.sighs.tactiweave.domain.effect.EffectDefinition;
import cc.sighs.tactiweave.domain.fact.FactKey;
import cc.sighs.tactiweave.domain.fact.FactSlice;
import java.util.*;

/** Cold definition. Native type identity is a namespaced value, never an EntityType. */
public record ActorDefinition(String id, Set<String> groups, FactSlice defaults,
                              List<EffectDefinition.Grant> intrinsicGrants, Classification classification,
                              Map<String, ResourceDescriptor> resources, List<cc.sighs.tactiweave.domain.mob.MobDefinition.Behavior> behaviors) {
    public ActorDefinition(String id, Set<String> groups, FactSlice defaults, List<EffectDefinition.Grant> intrinsicGrants,
                           Classification classification, Map<String, ResourceDescriptor> resources) {
        this(id, groups, defaults, intrinsicGrants, classification, resources, List.of());
    }

    public record SourcedGrant(String source, String ability) {}
    public List<SourcedGrant> grants() {
        var result = new ArrayList<SourcedGrant>();
        intrinsicGrants.forEach(g -> result.add(new SourcedGrant(id, g.ability())));
        for (var behavior : behaviors) behavior.abilities().stream().sorted().forEach(a -> result.add(new SourcedGrant(behavior.id(), a)));
        return List.copyOf(result);
    }
    /** Absent rule classifications stay unknown; native dimensions/type do not synthesize them. */
    public record Classification(String creatureType, String size, Set<String> tags) {
        public Classification {
            if (creatureType != null) FactKey.requireId(creatureType);
            if (size != null) FactKey.requireId(size);
            tags = Set.copyOf(tags); tags.forEach(FactKey::requireId);
            if (tags.size() > 64) throw new IllegalArgumentException("classification tags");
        }
        public static Classification unspecified() { return new Classification(null, null, Set.of()); }
    }
    /** Describes an existing Actor-owned resource. Declaration neither creates a balance nor implements refresh. */
    public record ResourceDescriptor(String unit, String capacityFact, String refreshRule) {
        public ResourceDescriptor {
            FactKey.requireId(unit);
            if (capacityFact != null) FactKey.requireId(capacityFact);
            if (refreshRule != null) FactKey.requireId(refreshRule);
        }
    }
    public ActorDefinition {
        FactKey.requireId(id);
        behaviors = List.copyOf(behaviors);
        var combined = new HashSet<>(groups);
        behaviors.forEach(behavior -> combined.addAll(behavior.groups()));
        groups = Set.copyOf(combined); Objects.requireNonNull(defaults);
        intrinsicGrants = List.copyOf(intrinsicGrants);
        Objects.requireNonNull(classification); resources = Map.copyOf(resources); resources.keySet().forEach(FactKey::requireId);
        if (resources.size() > 128) throw new IllegalArgumentException("resource descriptors");
        if (groups.size() > 64 || intrinsicGrants.size() > 64 || new HashSet<>(intrinsicGrants).size() != intrinsicGrants.size())
            throw new IllegalArgumentException("actor definition");
        groups.forEach(FactKey::requireId);
    }
}
