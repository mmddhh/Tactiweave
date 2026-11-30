package cc.sighs.twclassical;

import cc.sighs.tactiweave.platform.server.ai.MovementPorts;
import cc.sighs.twclassical.characters.DndEquipmentItems;
import net.neoforged.bus.api.IEventBus;
import cc.sighs.twclassical.mobs.server.ai.VanillaAiFamilies;
import cc.sighs.twclassical.mobs.server.creeper.CreeperAbilities;
import cc.sighs.twclassical.mobs.server.evoker.EvokerAbilities;
import cc.sighs.twclassical.mobs.server.evoker.FlyingMovementPort;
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
        NeoForge.EVENT_BUS.addListener(ClassicalBackgrounds::commands);
        DndEquipmentItems.register(modBus);
        ClassicalEffects.register();
        ClassicalActions.register();
        ClassFeatures.register();
        HealingWord.register();
        VanillaMeleeAdapters.register();
        CreeperAbilities.register();
        GhastAbilities.register();
        EvokerAbilities.register();
        ContentMobActions.register();
        SkeletonFamily.register();
        VanillaAiFamilies.register();
        MovementPorts.register(new MovementPorts.Registration(
                "dndturn:flying_navigation", 1, 10, new FlyingMovementPort()));
        NeoForge.EVENT_BUS.addListener(CreeperExplosion::onDetonate);
    }
}
