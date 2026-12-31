package cc.sighs.dndturn.domain.character;

import java.util.Objects;

/** Pure creation rule shared by the server command and the character-creation screen. */
public final class CharacterCreation {
    private CharacterCreation() {}

    public record Choice(String classId, String raceId, String subrace, String subclass,
                         AbilityScores bought, java.util.List<Ability> picks, int kit) {
        public Choice {
            Objects.requireNonNull(bought);
            picks = java.util.List.copyOf(picks);
            for (String id : java.util.List.of(classId, raceId, subrace, subclass))
                if (id.length() > 128) throw new IllegalArgumentException("character id");
            if (picks.size() > 6 || kit < 0) throw new IllegalArgumentException("character choices");
        }
    }

    public static CharacterState create(CharacterClass characterClass, CharacterRace race, Choice choice,
                                        java.util.List<Integer> bonuses, CharacterState.Creation receipt) {
        if (choice.kit() != receipt.kit()) throw new IllegalArgumentException("kit mismatch");
        if (!characterClass.id().equals("dndturn:" + choice.classId()) || !race.id().equals("dndturn:" + choice.raceId()))
            throw new IllegalArgumentException("character content mismatch");
        if (!PointBuy.isValid(choice.bought())) throw new IllegalArgumentException("point buy must spend exactly 27 points");
        if (bonuses.size() != choice.picks().size() || new java.util.HashSet<>(choice.picks()).size() != bonuses.size())
            throw new IllegalArgumentException("invalid ability selection");
        AbilityScores scores = choice.bought();
        for (int i = 0; i < bonuses.size(); i++) {
            Ability ability = choice.picks().get(i);
            int bonus = bonuses.get(i);
            if (bonus < 1 || bonus > 3 || scores.score(ability) + bonus > 20)
                throw new IllegalArgumentException("invalid ability increase");
            scores = scores.plus(ability, bonus);
        }
        var progression = new Progression(race.id(), "dndturn:" + choice.subrace(), characterClass.id(),
                choice.subclass().isEmpty() ? null : choice.subclass(), 1, 0, 0, java.util.Set.of());
        return new CharacterState(progression, scores, receipt);
    }

    public static int maxHp(CharacterClass characterClass, CharacterState character) {
        Objects.requireNonNull(characterClass);
        Objects.requireNonNull(character);
        return CharacterRules.expectedMaxHp(characterClass.hitDie(),
                character.modifier(Ability.CON), character.progression().level());
    }
}
