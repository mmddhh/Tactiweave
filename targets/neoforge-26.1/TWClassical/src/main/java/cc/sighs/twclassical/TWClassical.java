package cc.sighs.twclassical;

import cc.sighs.tactiweave.platform.server.ai.MovementPorts;
import cc.sighs.twclassical.characters.DndEquipmentItems;
import cc.sighs.twclassical.dice.DiceBlock;
import net.neoforged.bus.api.IEventBus;
import cc.sighs.twclassical.mobs.server.ai.VanillaAiFamilies;
import cc.sighs.twclassical.mobs.server.creeper.CreeperAbilities;
import cc.sighs.twclassical.mobs.server.evoker.EvokerAbilities;
import cc.sighs.twclassical.mobs.server.ai.SpatialMovementPort;
import cc.sighs.twclassical.mobs.server.ghast.GhastAbilities;
import cc.sighs.twclassical.mobs.server.melee.VanillaMeleeAdapters;
import cc.sighs.twclassical.mobs.server.mob.ContentMobActions;
import cc.sighs.twclassical.mobs.server.skeleton.SkeletonFamily;
import cc.sighs.twclassical.mobs.server.creeper.CreeperExplosion;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod("twclassical")
public final class TWClassical {
    public TWClassical(IEventBus modBus) {
        ClassicalDefaults.register();
        ClassicalRest.register();
        NeoForge.EVENT_BUS.addListener(ClassicalMilestones::commands);
        NeoForge.EVENT_BUS.addListener(LegendaryResistance::onFailure);
        NeoForge.EVENT_BUS.addListener(ClassicalBackgrounds::commands);
        DndEquipmentItems.register(modBus);
        DiceBlock.register(modBus);
        ClassicalEffects.register();
        NeoForge.EVENT_BUS.addListener(cc.sighs.twclassical.mobs.server.ai.WardenDarkness::endTurn);
        ClassicalActions.register();
        ClassFeatures.register();
        HealingWord.register();
        VanillaMeleeAdapters.register();
        CreeperAbilities.register();
        GhastAbilities.register();
        EvokerAbilities.register();
        cc.sighs.twclassical.mobs.server.mob.WitchPotions.register();
        ContentMobActions.register();
        SkeletonFamily.register();
        VanillaAiFamilies.register();
        MovementPorts.register(new MovementPorts.Registration(
                "dndturn:flying_navigation", 10, new SpatialMovementPort()));
        MovementPorts.register(new MovementPorts.Registration("twclassical:investigate_vibration", 10,
            new cc.sighs.twclassical.mobs.server.ai.WardenMovement()));
        NeoForge.EVENT_BUS.addListener(CreeperExplosion::onDetonate);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) ->
            cc.sighs.twclassical.mobs.server.mob.MobAttackPresentation.tick(event.getServer()));
    }
}
