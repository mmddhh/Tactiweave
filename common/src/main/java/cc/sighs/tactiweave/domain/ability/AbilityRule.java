package cc.sighs.tactiweave.domain.ability;

import cc.sighs.tactiweave.domain.resolution.ResolutionContext;
import cc.sighs.tactiweave.domain.resolution.RuleResolver;

/** Pure rule implementation selected by the registered ability definition. */
@FunctionalInterface
public interface AbilityRule {
    RuleResolver.Resolution resolve(ResolutionContext context);
}
