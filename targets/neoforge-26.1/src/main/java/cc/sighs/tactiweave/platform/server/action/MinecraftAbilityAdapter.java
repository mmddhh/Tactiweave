package cc.sighs.tactiweave.platform.server.action;

import cc.sighs.tactiweave.platform.server.ability.MinecraftAbilityFacts;
import cc.sighs.tactiweave.platform.server.action.AbilityExecutor;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;

/** Convenience for audited built-ins sharing capture and execution implementation.
 * The registry stores the two ports separately; extensions may supply independent objects.
 */
public abstract class MinecraftAbilityAdapter extends AbilityExecutor implements MinecraftAbilityFacts {
    protected MinecraftAbilityAdapter(AbilityDefinition definition) { super(definition); }
}
