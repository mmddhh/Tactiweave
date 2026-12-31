package cc.sighs.dndturn.domain.mob;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/** Damage segments share one attack roll and one final toughness deduction. */
public record DamagePacket(List<DamageComponent> components) {
    public DamagePacket {
        components = List.copyOf(components);
        if (components.isEmpty() || components.size() > 8) throw new IllegalArgumentException("damage packet");
    }

    public record Save(int die, int bonus, int dc, boolean success) {}

    public record Resolved(DamageComponent component, List<Integer> dice, int rolled, Save save,
                           boolean magical, boolean immune, boolean resisted, boolean vulnerable, int applied) {
        public Resolved {
            dice = List.copyOf(dice);
            if (dice.size() != component.dice() || dice.stream().anyMatch(n -> n < 1 || n > component.sides())
                    || rolled != component.flatBonus() + dice.stream().mapToInt(Integer::intValue).sum() || applied < 0)
                throw new IllegalArgumentException("damage segment");
        }
    }

    public List<Resolved> resolve(DefenseProfile defense, Random random, Save save, int saveFrom, boolean half) {
        Objects.requireNonNull(defense);
        Objects.requireNonNull(random);
        var result = new ArrayList<Resolved>();
        for (var component : components) {
            var dice = new ArrayList<Integer>();
            int rolled = component.flatBonus();
            for (int i = 0; i < component.dice(); i++) {
                int die = 1 + random.nextInt(component.sides());
                dice.add(die);
                rolled += die;
            }
            var type = component.type();
            var check = result.size() >= saveFrom ? save : null;
            int amount = check != null && check.success() ? (half ? rolled / 2 : 0) : rolled;
            result.add(new Resolved(component, dice, rolled, check, defense.magical(),
                    defense.immunities().contains(type), defense.resistances().contains(type),
                    defense.vulnerabilities().contains(type), defense.apply(type, amount)));
        }
        return List.copyOf(result);
    }
}
