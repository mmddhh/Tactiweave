package cc.sighs.tactiweave.domain.effect;

import cc.sighs.tactiweave.domain.ability.AbilityRegistry;
import java.util.*;

public final class EffectRegistry {
    private final Map<String, EffectDefinition> definitions = new LinkedHashMap<>();
    private boolean frozen;
    public void register(EffectDefinition definition) {
        Objects.requireNonNull(definition);
        if (frozen || definitions.size() >= 128 || definitions.containsKey(definition.id()))
            throw new IllegalStateException("effect registration closed or duplicate");
        definitions.put(definition.id(), definition);
    }
    public void freeze(AbilityRegistry abilities) {
        for (var definition : definitions.values()) for (var grant : definition.grants()) abilities.require(grant.ability());
        frozen = true;
    }
    public void require(EffectDefinition definition) {
        if (!definition.equals(definitions.get(definition.id()))) throw new IllegalStateException("effect definition unavailable or changed: " + definition.id());
    }
    public EffectDefinition require(String id) {
        var definition = definitions.get(id);
        if (definition == null)
            throw new IllegalStateException("effect definition unavailable or changed: " + id);
        return definition;
    }
    public List<EffectDefinition> definitions() { return List.copyOf(definitions.values()); }
}
