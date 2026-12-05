package cc.sighs.tactiweave.platform.server.character;

import cc.sighs.tactiweave.domain.character.ArmorCategory;
import cc.sighs.tactiweave.domain.character.CharacterRules;
import cc.sighs.tactiweave.domain.character.CharacterState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/** Native equipment observations resolved against the encounter's immutable rules catalog. */
public final class PlayerArmorRules {
    private PlayerArmorRules() {}

    public static int armorBonus(LivingEntity target, CharacterState character, cc.sighs.tactiweave.domain.character.RulesCatalog catalog) {
        if (!(target instanceof Player player) || character == null || !character.created()) return 0;
        var armor = wornArmor(player, catalog);
        int dex = character.modifier(cc.sighs.tactiweave.domain.character.Ability.DEX);
        // The native defense snapshot already includes the held shield.
        var definition = catalog.requireClass(character.progression().classId());
        if (definition.policy() != null)
            return CharacterContentLoader.policy(definition).armorBonus(character, armor);
        return armor == null
            ? CharacterRules.armorClass(ArmorCategory.NONE, 0, dex, false)
            : CharacterRules.armorClass(armor.category(), armor.baseAc(), dex, false);
    }

    public static cc.sighs.tactiweave.domain.character.EquipmentRules.Armor wornArmor(Player player,
            cc.sighs.tactiweave.domain.character.RulesCatalog catalog) {
        var bindings = catalog.armorBindings();
        cc.sighs.tactiweave.domain.character.EquipmentRules.ArmorBinding found = null;
        for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack stack = player.getItemBySlot(slot);
            if (stack.isEmpty()) return null;
            var profile = bindings.get(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            if (profile == null || !profile.slot().name().equals(slot.name())) return null;
            if (found == null) found = profile;
            else if (!found.setId().equals(profile.setId()) || !found.rule().equals(profile.rule())) return null;
        }
        return found == null ? null : found.rule();
    }

}
