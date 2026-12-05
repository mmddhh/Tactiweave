package cc.sighs.tactiweave.platform.server.action;

import cc.sighs.tactiweave.platform.server.ability.MinecraftAbilityFacts;
import cc.sighs.tactiweave.platform.server.action.AbilityExecutor;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;

/** Convenience for audited built-ins sharing capture and execution implementation.
 * The registry stores the two ports separately; extensions may supply independent objects.
 */
public abstract class MinecraftAbilityAdapter implements MinecraftAbilityFacts, AbilityExecutor {
    private final AbilityDefinition definition;
    protected MinecraftAbilityAdapter(AbilityDefinition definition) {
        this.definition = java.util.Objects.requireNonNull(definition);
    }
    @Override public final AbilityDefinition definition() { return definition; }
}
