package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.Objects;
import java.util.UUID;

/** Character and native entity identity at admission, bound to an immutable catalog. */
public record ParticipantContent(UUID actor, String definitionId,
                                 CharacterState character, String entityType, String catalogRevision) {
    public ParticipantContent {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(character);
        FactKey.requireId(entityType);
        if (definitionId.isBlank() || catalogRevision.isBlank())
            throw new IllegalArgumentException("participant definition evidence");
    }
}
