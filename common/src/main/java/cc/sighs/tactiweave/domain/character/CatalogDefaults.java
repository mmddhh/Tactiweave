package cc.sighs.tactiweave.domain.character;

import cc.sighs.tactiweave.domain.mob.MobDefinition;
import java.util.List;
import java.util.Map;
import cc.sighs.tactiweave.domain.encounter.TurnAllowance;

/** Default monster profile and XP thresholds captured with the installed ruleset. */
public record CatalogDefaults(MobDefinition mob, List<Integer> experience, TurnAllowance turns, Map<String, ClassEconomy> classes) {
    public static final CatalogDefaults EMPTY = new CatalogDefaults(null, List.of(), TurnAllowance.EMPTY, Map.of());

    public CatalogDefaults {
        experience = List.copyOf(experience);
        java.util.Objects.requireNonNull(turns);
        classes = Map.copyOf(classes);
        classes.keySet().forEach(cc.sighs.tactiweave.domain.fact.FactKey::requireId);
        if (experience.size() > DndLeveling.MAX_LEVEL || !experience.isEmpty() && experience.get(0) != 0)
            throw new IllegalArgumentException("invalid experience table");
        for (int n = 1; n < experience.size(); n++)
            if (experience.get(n) <= experience.get(n - 1))
                throw new IllegalArgumentException("experience thresholds must increase");
    }

    public TurnAllowance allowance(CharacterState character) {
        if (!character.created()) return turns;
        var progression = character.progression();
        var rules = classes.get(progression.classId());
        return rules == null ? turns : turns.withSteps(rules.attacks().get(progression.level() - 1));
    }

    public int levelForExperience(int xp) {
        if (experience.isEmpty()) throw new IllegalStateException("no experience progression installed");
        int level = 1;
        while (level < experience.size() && xp >= experience.get(level)) level++;
        return level;
    }

    public int experienceForLevel(int level) {
        return level < 1 || level > experience.size() ? 0 : experience.get(level - 1);
    }
}
