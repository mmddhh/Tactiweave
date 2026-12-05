package cc.sighs.twclassical;

import cc.sighs.twclassical.rules.ClassicalAbilities;
import cc.sighs.tactiweave.domain.ai.AiAbilitySemantics;
import cc.sighs.tactiweave.domain.ai.AiAffordance;
import cc.sighs.tactiweave.platform.server.ai.AiDefinitions;
import java.util.Set;
import cc.sighs.tactiweave.platform.spatial.ProjectileProfiles;
import cc.sighs.tactiweave.platform.spatial.ProjectileProfiles.Model;
import cc.sighs.tactiweave.platform.spatial.ProjectileProfiles.Profile;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.action.VanillaBehaviors.*;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.core.component.DataComponents;
import cc.sighs.twclassical.action.*;
import cc.sighs.twclassical.action.ItemActions.*;

final class ClassicalActions {
    private ClassicalActions() {}

    private static <T extends AbilityExecutor & cc.sighs.tactiweave.platform.server.ability.MinecraftAbilityFacts> void register(T adapter) {
        AbilityExecutors.register(adapter.definition(), adapter, adapter);
    }
    static void register() {
        cc.sighs.tactiweave.platform.server.entity.MinecraftProjectiles.register("dndturn:egg", net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEgg.class);
        cc.sighs.tactiweave.platform.server.entity.MinecraftProjectiles.register("dndturn:experience_bottle", net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownExperienceBottle.class);
        cc.sighs.tactiweave.platform.server.entity.MinecraftProjectiles.register("dndturn:splash_potion", net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion.class);
        cc.sighs.tactiweave.platform.server.entity.MinecraftProjectiles.register("dndturn:fishing_rod", net.minecraft.world.entity.projectile.FishingHook.class);
        register(new SacredFlame());
        ProjectileProfiles.register("dndturn:bow", new Profile(3, .05, 0, Model.ARROW));
        ProjectileProfiles.register("dndturn:crossbow", new Profile(3.15, .05, 0, Model.CROSSBOW));
        ProjectileProfiles.register("dndturn:fishing_rod", new Profile(1.1, .03, 0, Model.FISHING));
        ProjectileProfiles.register("dndturn:snowball", new Profile(1.5, .03, 0, Model.THROWABLE));
        ProjectileProfiles.register("dndturn:egg", new Profile(1.5, .03, 0, Model.THROWABLE));
        ProjectileProfiles.register("dndturn:experience_bottle", new Profile(.7, .07, -20, Model.THROWABLE));
        ProjectileProfiles.register("dndturn:splash_potion", new Profile(.5, .05, -20, Model.THROWABLE));
        register(new Move(ClassicalAbilities.require("dndturn:move")));
        register(new Melee(ClassicalAbilities.require("dndturn:melee")));
        var melee = ClassicalAbilities.require("dndturn:intrinsic_melee");
        AbilityExecutors.register(melee, new IntrinsicMelee.Facts(), new IntrinsicMelee(melee));
        register(new BlockUse(ClassicalAbilities.require("dndturn:block")));
        register(new ItemOnBlock(ClassicalAbilities.require("dndturn:place"), s -> s.getItem() instanceof BlockItem, s -> false));
        register(new ItemOnBlock(ClassicalAbilities.require("dndturn:tool"), s -> !s.isEmpty() && !(s.getItem() instanceof BlockItem),
                s -> NativeUse.supportsUse(s) || s.has(DataComponents.CONSUMABLE)));
        register(new Brush(ClassicalAbilities.require("dndturn:brush")));
        register(new PlacedEntityBehavior(ClassicalAbilities.require("dndturn:spawn_item")));
        register(new FishingBehavior(ClassicalAbilities.require("dndturn:fishing_rod"), false));
        register(new FishingBehavior(ClassicalAbilities.require("dndturn:reel"), true));
        register(new Break(ClassicalAbilities.require("dndturn:break")));
        register(new Consume(ClassicalAbilities.require("dndturn:consume")));
        register(new NativeUse());
        register(new Equip(ClassicalAbilities.require("dndturn:equip")));
        register(new Bucket(ClassicalAbilities.require("dndturn:bucket")));
        register(new Bottle(ClassicalAbilities.require("dndturn:bottle")));
        register(new EntityItem(ClassicalAbilities.require("dndturn:entity_item")));
        register(new RangedBehavior(ClassicalAbilities.require("dndturn:bow"), Items.BOW));
        register(new RangedBehavior(ClassicalAbilities.require("dndturn:crossbow"), Items.CROSSBOW));
        register(new RangedBehavior(ClassicalAbilities.require("dndturn:snowball"), Items.SNOWBALL));
        register(new ThrownItemBehavior(ClassicalAbilities.require("dndturn:egg"), Items.EGG));
        register(new ThrownItemBehavior(ClassicalAbilities.require("dndturn:experience_bottle"), Items.EXPERIENCE_BOTTLE));
        register(new ThrownItemBehavior(ClassicalAbilities.require("dndturn:splash_potion"), Items.SPLASH_POTION));

        var bow = ClassicalAbilities.require("dndturn:equipment_bow");
        AbilityExecutors.register(bow, new EquippedRanged.Facts(Items.BOW, Items.ARROW, net.minecraft.world.item.ArrowItem.class), new EquippedRanged(bow));
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key("dndturn:intrinsic_melee"),
            Set.of(AiAffordance.DAMAGE, AiAffordance.MELEE, AiAffordance.SINGLE_TARGET, AiAffordance.RESOURCE_CHEAP));
        AiDefinitions.SEMANTICS.register(new AiAbilitySemantics.Key("dndturn:equipment_bow"),
            Set.of(AiAffordance.DAMAGE, AiAffordance.RANGED, AiAffordance.SINGLE_TARGET));
    }
}
