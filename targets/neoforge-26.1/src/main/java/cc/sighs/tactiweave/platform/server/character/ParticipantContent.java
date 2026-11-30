package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.CharacterClass;
import cc.sighs.tactiweave.domain.character.CharacterRace;
import cc.sighs.tactiweave.domain.character.CharacterState;
import cc.sighs.tactiweave.domain.character.RulesCatalog;
import cc.sighs.tactiweave.domain.resolution.AttackProfile;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One participant's immutable content evidence, captured when the encounter starts. */
public record ParticipantContent(UUID actor, String definitionId, int definitionVersion,
                                 CharacterState character, CharacterClass characterClass,
                                 CharacterRace characterRace, AttackProfile attackProfile, String catalogRevision) {
    public ParticipantContent {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(definitionId);
        Objects.requireNonNull(character);
        Objects.requireNonNull(catalogRevision);
        if (catalogRevision.isBlank()) throw new IllegalArgumentException("participant catalog revision");
        if (definitionId.isBlank() || definitionVersion < 1)
            throw new IllegalArgumentException("participant definition evidence");
        if (character.created() != (characterClass != null) || character.created() != (characterRace != null))
            throw new IllegalArgumentException("participant character content mismatch");
    }
    public int movementTicks(int base) {
        return movementTicks(base, null);
    }
    public int movementTicks(int base, cc.sighs.tactiweave.domain.character.EquipmentRules.Armor armor) {
        if (characterClass == null || characterClass.policy() == null) return base;
        return CharacterContentLoader.policy(characterClass).movementTicks(character, characterRace, armor, base);
    }
}
