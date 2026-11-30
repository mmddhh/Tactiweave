package cc.sighs.tactiweave.domain.character;

import cc.sighs.tactiweave.domain.mob.MobDefinition;
import java.util.List;
import java.util.Map;
import cc.sighs.tactiweave.domain.encounter.TurnAllowance;

/** Default monster profile and XP thresholds captured with the installed ruleset. */
public record CatalogDefaults(MobDefinition mob, List<Integer> experience, TurnAllowance turns, Map<String, ClassEconomy> classes) {
    public static final CatalogDefaults EMPTY = new CatalogDefaults(null, List.of(), TurnAllowance.EMPTY, Map.of());

    public CatalogDefaults {
        experience = new CharacterPolicy.ExperienceTable(experience).thresholds();
        java.util.Objects.requireNonNull(turns);
        classes = Map.copyOf(classes);
        classes.keySet().forEach(cc.sighs.tactiweave.domain.fact.FactKey::requireId);
    }

    public TurnAllowance allowance(CharacterState character) {
        if (!character.created()) return turns;
        var progression = character.progression();
        var rules = classes.get(progression.classId());
        return rules == null ? turns : turns.withSteps(rules.attacks().get(progression.level() - 1));
    }

    public int levelForExperience(int xp) {
        return new CharacterPolicy.ExperienceTable(experience).level(xp);
    }

    public int experienceForLevel(int level) {
        return new CharacterPolicy.ExperienceTable(experience).threshold(level);
    }
}
