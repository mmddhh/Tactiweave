package cc.sighs.dndturn.domain.character;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Player-only character state. Non-players keep an empty state; creation is explicit. */
public record CharacterState(Progression progression, AbilityScores abilities, Creation creation) {
    public enum Delivery { UNKNOWN, INVENTORY, DROPPED_REMAINDER, REJECTED }

    public record Equipment(String item, int count, int inserted, int dropped, Delivery result) {
        public Equipment {
            Objects.requireNonNull(result);
            if (item == null || item.isBlank() || item.length() > 256 || count < 1 || count > 99
                    || inserted < 0 || dropped < 0 || inserted + dropped > count
                    || result == Delivery.INVENTORY && inserted != count
                    || result == Delivery.DROPPED_REMAINDER && (dropped == 0 || inserted + dropped != count))
                throw new IllegalArgumentException("equipment observation");
        }
    }

    public record Creation(UUID operation, int kit, List<Equipment> equipment) {
        public Creation {
            Objects.requireNonNull(operation);
            equipment = List.copyOf(equipment);
            if (kit < 0 || equipment.size() > 64) throw new IllegalArgumentException("equipment kit");
        }
    }

    public CharacterState {
        if ((progression == null) != (abilities == null) || (progression == null) != (creation == null))
            throw new IllegalArgumentException("incomplete character");
    }

    public static CharacterState empty() { return new CharacterState(null, null, null); }

    public boolean created() { return progression != null; }

    public int modifier(Ability ability) {
        return requireAbilities().modifier(Objects.requireNonNull(ability));
    }

    public int proficiencyBonus() { return requireProgression().proficiencyBonus(); }

    public CharacterState withProgression(Progression value) {
        return new CharacterState(Objects.requireNonNull(value), requireAbilities(), creation);
    }

    public CharacterState withAbilities(AbilityScores value) {
        return new CharacterState(requireProgression(), Objects.requireNonNull(value), creation);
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
