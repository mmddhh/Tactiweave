package cc.sighs.tactiweave.platform.bootstrap;

import cc.sighs.tactiweave.platform.server.ai.GroundMovementPort;
import cc.sighs.tactiweave.platform.server.ai.MovementPorts;
import cc.sighs.tactiweave.platform.server.damage.TacticalDamageContext;
import cc.sighs.tactiweave.platform.server.runtime.MinecraftCombatRuntime;
import cc.sighs.tactiweave.platform.server.runtime.EnvironmentExplosion;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(TactiweaveNeoForge.MOD_ID)
public final class TactiweaveNeoForge {
    public static final String MOD_ID = cc.sighs.tactiweave.platform.ModIdentity.MOD_ID;

    public TactiweaveNeoForge(IEventBus modBus) {
        MovementPorts.register(new MovementPorts.Registration(
                "dndturn:ground_navigation", 1, 0, new GroundMovementPort()));
        NeoForge.EVENT_BUS.addListener(cc.sighs.tactiweave.platform.server.damage.CombatNexusAdapter::register);
        NeoForge.EVENT_BUS.addListener(cc.sighs.tactiweave.platform.server.effect.vanilla.EncounterEffectClock::register);
        modBus.addListener(PayloadRegistration::register);
        modBus.addListener((net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent event) ->
            event.enqueueWork(RegistrationLifecycle::freeze));
        NeoForge.EVENT_BUS.addListener(TacticalCommands::register);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onEntityTickPost);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onServerTick);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onLogout);
        NeoForge.EVENT_BUS.addListener(cc.sighs.tactiweave.platform.server.character.CharacterOptions::onLogin);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onStartTracking);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onStopTracking);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onDeath);
        NeoForge.EVENT_BUS.addListener(cc.sighs.tactiweave.platform.server.runtime.DamageHooks::onIncoming);
        NeoForge.EVENT_BUS.addListener(EnvironmentExplosion::onDetonate);
        NeoForge.EVENT_BUS.addListener(TacticalDamageContext::onKnockback);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onEntityLeaveLevel);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onEntityJoinLevel);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onProjectileImpact);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onDimensionChange);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onServerStarted);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onServerStopping);
        NeoForge.EVENT_BUS.addListener(MinecraftCombatRuntime::onServerStopped);
    }
}
