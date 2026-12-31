package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.character.CharacterClass;
import cc.sighs.dndturn.domain.character.CharacterRace;
import cc.sighs.dndturn.domain.character.CharacterState;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.domain.resolution.AttackProfile;
import java.util.Objects;
import java.util.UUID;

/** One participant's immutable content evidence, captured when the encounter starts. */
public record ParticipantContent(UUID actor, UUID continuity, String entityType, String dimension,
                                 String contentRevision, String definitionId, int definitionVersion,
                                 CharacterState character, CharacterClass characterClass,
                                 CharacterRace characterRace,
                                 cc.sighs.dndturn.domain.character.CreationOptions.Profession profession,
                                 boolean configuredMob, MobDefinition mob) {
    public cc.sighs.dndturn.domain.mob.MobAction rangedAction() {
        return mob == null ? null : mob.actions().stream().filter(a -> a.kind() ==
                cc.sighs.dndturn.domain.mob.MobAction.Kind.ATTACK && a.range() > 0 && !a.damage().isEmpty())
                .findFirst().orElse(null);
    }

    public AttackProfile rangedProfile() {
        var action = rangedAction();
        return action == null ? null : new AttackProfile(action.attackBonus(),
                new cc.sighs.dndturn.domain.mob.DamagePacket(action.damage()), action.magical());
    }

    public AttackProfile attackProfile() {
        if (mob == null) return null;
        for (var action : mob.actions()) {
            if (action.kind() != cc.sighs.dndturn.domain.mob.MobAction.Kind.ATTACK || action.range() > 0
                    || action.activation() != cc.sighs.dndturn.domain.mob.MobAction.Activation.MAIN || action.damage().isEmpty()) continue;
            return new AttackProfile(action.attackBonus(),
                    new cc.sighs.dndturn.domain.mob.DamagePacket(action.damage()), action.magical());
        }
        return null;
    }

    public ParticipantContent {
        Objects.requireNonNull(actor);
        Objects.requireNonNull(continuity);
        if (entityType.isBlank() || dimension.isBlank() || contentRevision.isBlank()
                || mob != null && !entityType.equals(mob.id()))
            throw new IllegalArgumentException("invalid participant continuity evidence");
        Objects.requireNonNull(definitionId);
        Objects.requireNonNull(character);
        if (character.created() && (characterClass == null || characterRace == null
                || !character.progression().classId().equals(characterClass.id())
                || !character.progression().raceId().equals(characterRace.id())))
            throw new IllegalArgumentException("character definition mismatch");
        if (configuredMob && mob == null) throw new IllegalArgumentException("missing configured mob");
        if (definitionId.isBlank() || definitionVersion < 1)
            throw new IllegalArgumentException("participant definition evidence");
        if (character.created() != (profession != null) || character.created() != (characterClass != null) || character.created() != (characterRace != null))
            throw new IllegalArgumentException("participant character content mismatch");
    }
}
