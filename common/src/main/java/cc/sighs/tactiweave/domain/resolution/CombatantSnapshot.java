package cc.sighs.tactiweave.domain.resolution;
import cc.sighs.tactiweave.domain.encounter.MemberView;

import cc.sighs.tactiweave.domain.actor.ActorSnapshot;
import java.util.Objects;

/** Encounter remains the sole writer; this composition cannot spend resources or roll initiative. */
public record CombatantSnapshot(ActorSnapshot actor, MemberView participant) {
    public CombatantSnapshot {
        Objects.requireNonNull(actor);
        if (participant != null && !actor.actor().equals(participant.id()))
            throw new IllegalArgumentException("participant mismatch");
    }
}
