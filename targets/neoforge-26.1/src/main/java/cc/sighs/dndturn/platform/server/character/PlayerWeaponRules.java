package cc.sighs.dndturn.platform.server.character;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.mob.DamageComponent;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DamageType;
import java.util.List;
import cc.sighs.dndturn.domain.character.CharacterState;
import cc.sighs.dndturn.domain.resolution.AttackProfile;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** Turn-based d20 weapon profile for player attacks; class kits only, no real-time combat hooks. */
public final class PlayerWeaponRules {
    private PlayerWeaponRules() {}

    public static AttackProfile profile(ServerPlayer player, CharacterState character) {
        if (character == null || !character.created()) return null;
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) return null;
        return profileFor(character, BuiltInRegistries.ITEM.getKey(held.getItem()).getPath(),
            player.getOffhandItem().isEmpty());
    }

    public static AttackProfile profileFor(CharacterState character, String itemPath) {
        return profileFor(character, itemPath, true);
    }

    public static AttackProfile profileFor(CharacterState character, String itemPath, boolean offhandEmpty) {
        if (character == null || !character.created() || itemPath == null || itemPath.isBlank()) return null;
        String path = itemPath.contains(":") ? itemPath.substring(itemPath.indexOf(':') + 1) : itemPath;
        if (path.startsWith("iron_")) path = path.substring("iron_".length());
        var spec = DndEquipmentCatalog.WEAPONS.get(path);
        if (spec == null) return null;
        Ability ability = spec.finesse()
            ? (character.modifier(Ability.DEX) > character.modifier(Ability.STR) ? Ability.DEX : Ability.STR)
            : spec.ability();
        int sides = spec.versatileSides() > 0 && offhandEmpty ? spec.versatileSides() : spec.sides();
        int attackBonus = character.progression().proficiencyBonus() + character.modifier(ability);
        int damageBonus = Math.max(0, character.modifier(ability));
        var segment = new DamageComponent(spec.dice(), sides, damageBonus, DamageType.byId(spec.damageType()));
        return new AttackProfile(attackBonus, new DamagePacket(List.of(segment)), false);
    }
}
