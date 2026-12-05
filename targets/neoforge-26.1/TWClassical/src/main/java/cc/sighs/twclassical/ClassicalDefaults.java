package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.character.Ability;

import cc.sighs.tactiweave.domain.character.CatalogDefaults;
import cc.sighs.tactiweave.domain.mob.*;
import cc.sighs.tactiweave.platform.server.character.CharacterContentLoader;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ClassicalDefaults {
    static final cc.sighs.tactiweave.domain.character.CharacterPolicy.Reference POLICY =
        new cc.sighs.tactiweave.domain.character.CharacterPolicy.Reference("twclassical:classical");
    private ClassicalDefaults() {}

    static void register() {
        CharacterContentLoader.registerPolicy(POLICY, new ClassicalCharacterPolicy(), true);
        var attack = new MobAction.Attack("melee", 5, 3, 0,
                List.of(new DamageComponent(0, 0, 10, DamageType.BLUDGEONING)));
        var mob = new MobDefinition("twclassical:default_mob",
                java.util.Arrays.stream(Ability.values()).collect(java.util.stream.Collectors.toMap(ability -> ability, ability -> 10)), Map.of(), Map.of(MovementMode.GROUND, 30),
                Set.of(), Set.of(), Set.of(), Set.of(), List.of(), List.of(attack), List.of(), 1, 0, 0, java.util.Set.of("twclassical"));
        CharacterContentLoader.registerDefaults(new CatalogDefaults(mob, List.of(
                0, 300, 900, 2_700, 6_500, 14_000, 23_000, 34_000, 48_000, 64_000,
                85_000, 100_000, 120_000, 140_000, 165_000, 195_000, 225_000, 265_000, 305_000, 355_000),
                new cc.sighs.tactiweave.domain.encounter.TurnAllowance(1, 1, 1, 1, Set.of("minecraft:attack",
                        "dndturn:melee", "dndturn:intrinsic_melee", "dndturn:bow", "dndturn:crossbow", "dndturn:equipment_bow")),
                ClassicalProgression.classes()));
    }

}
