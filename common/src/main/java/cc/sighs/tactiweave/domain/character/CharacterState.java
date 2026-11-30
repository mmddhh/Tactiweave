package cc.sighs.tactiweave.domain.character;

import java.util.Objects;

/** Player-only character state. Non-players keep an empty state; creation is explicit. */
public record CharacterState(Progression progression, AbilityScores abilities, Extension extension) {
    public record Extension(CharacterPolicy.Reference policy, java.util.Map<String, String> values) {
        public Extension {
            Objects.requireNonNull(policy);
            values = java.util.Map.copyOf(values);
            if (values.size() > 16) throw new IllegalArgumentException("too many character extension fields");
            values.forEach((key, value) -> {
                if (!key.matches("[a-z][a-z0-9_]{0,31}") || value.length() > 128)
                    throw new IllegalArgumentException("character extension field");
            });
        }
    }
    public CharacterState(Progression progression, AbilityScores abilities) { this(progression, abilities, null); }
    public CharacterState {
        if ((progression == null) != (abilities == null) || progression == null && extension != null)
            throw new IllegalArgumentException("incomplete character");
    }

    public static CharacterState empty() { return new CharacterState(null, null); }

    public boolean created() { return progression != null; }

    public int modifier(Ability ability) {
        return requireAbilities().modifier(Objects.requireNonNull(ability));
    }

    public int proficiencyBonus() { return requireProgression().proficiencyBonus(); }

    public CharacterState withProgression(Progression value) {
        return new CharacterState(Objects.requireNonNull(value), requireAbilities(), extension);
    }

    public CharacterState withAbilities(AbilityScores value) {
        return new CharacterState(requireProgression(), Objects.requireNonNull(value), extension);
    }

    private Progression requireProgression() {
        if (progression == null) throw new IllegalStateException("character has not been created");
        return progression;
    }

    private AbilityScores requireAbilities() {
        if (abilities == null) throw new IllegalStateException("character has not been created");
        return abilities;
    }
}
