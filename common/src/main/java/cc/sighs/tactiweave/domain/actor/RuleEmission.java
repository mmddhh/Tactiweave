package cc.sighs.tactiweave.domain.actor;

/** Detached rule output; neither branch is a native execution permit. */
public sealed interface RuleEmission permits ActorStates.WaveChange, TriggeredAbilityInvocation {}
