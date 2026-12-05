package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.RulesCatalog;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Content revision and participant evidence pinned to one encounter. */
public record EncounterContent(String encounterId, RulesCatalog content,
                               Map<UUID, ParticipantContent> participants, Map<String, RulesCatalog> catalogs) {
    public EncounterContent {
        Objects.requireNonNull(encounterId);
        Objects.requireNonNull(content);
        participants = Map.copyOf(participants);
        var referenced = new java.util.LinkedHashMap<String, RulesCatalog>();
        referenced.put(content.revision(), catalogs.get(content.revision()));
        for (var member : participants.values()) {
            var catalog = catalogs.get(member.catalogRevision());
            if (catalog == null) throw new IllegalArgumentException("participant catalog missing");
            referenced.put(member.catalogRevision(), catalog);
        }
        catalogs = Map.copyOf(referenced);
        if (catalogs.size() > 64 || !content.equals(catalogs.get(content.revision())))
            throw new IllegalArgumentException("encounter catalog bindings");
        for (var entry : catalogs.entrySet()) if (!entry.getKey().equals(entry.getValue().revision()))
            throw new IllegalArgumentException("catalog semantic identity mismatch");
        for (var entry : participants.entrySet()) {
            var id = entry.getKey();
            var value = entry.getValue();
            if (!id.equals(value.actor())) throw new IllegalArgumentException("participant key mismatch");
            var catalog = catalogs.get(value.catalogRevision());
            if (value.character().created()) {
                catalog.requireClass(value.character().progression().classId());
                catalog.requireRace(value.character().progression().raceId());
            }
        }
        if (participants.size() > 512) throw new IllegalArgumentException("encounter content bound");
    }

    public EncounterContent(String encounterId, RulesCatalog content, Map<UUID,ParticipantContent> participants) {
        this(encounterId, content, participants, Map.of(content.revision(),content));
    }
    public RulesCatalog contentFor(UUID actor) {
        return catalogs.get(require(actor).catalogRevision());
    }

    public cc.sighs.tactiweave.domain.character.CharacterClass characterClass(UUID actor) {
        var character = require(actor).character();
        return character.created() ? contentFor(actor).requireClass(character.progression().classId()) : null;
    }

    public double healthScale(UUID actor, double nativeMaximum) {
        var definition = characterClass(actor);
        if (definition == null) return 1;
        int bonus = CharacterContentLoader.policy(definition).healthBonus(definition, require(actor).character());
        var progression = require(actor).character().progression();
        if (progression.subraceId() != null) {
            var subrace = contentFor(actor).requireRace(progression.raceId()).subraces().get(progression.subraceId());
            if (subrace == null) throw new IllegalStateException("bound subrace missing");
            bonus = Math.addExact(bonus, Math.multiplyExact(subrace.healthPerLevel(), progression.level()));
        }
        return cc.sighs.tactiweave.domain.character.CharacterRules.healthScale(nativeMaximum, bonus);
    }

    public int movementTicks(UUID actor, int base, cc.sighs.tactiweave.domain.character.EquipmentRules.Armor armor) {
        var definition = characterClass(actor);
        if (definition == null || definition.policy() == null) return base;
        var character = require(actor).character();
        var race = contentFor(actor).requireRace(character.progression().raceId());
        return CharacterContentLoader.policy(definition).movementTicks(character, race, armor, base);
    }

    public cc.sighs.tactiweave.domain.resolution.AttackProfile attackProfile(UUID actor) {
        return contentFor(actor).attackProfile(require(actor).entityType());
    }

    public ParticipantContent require(UUID actor) {
        ParticipantContent value = participants.get(actor);
        if (value == null) throw new IllegalStateException("participant content missing: " + actor);
        return value;
    }
}
