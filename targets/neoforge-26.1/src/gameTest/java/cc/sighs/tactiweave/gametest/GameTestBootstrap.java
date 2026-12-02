package cc.sighs.tactiweave.gametest;

import cc.sighs.tactiweave.compat.ArcheryExtension;
import cc.sighs.tactiweave.platform.server.actor.EffectReactionChecks;
import cc.sighs.tactiweave.platform.server.builtin.creeper.CreeperEffectChecks;
import cc.sighs.tactiweave.platform.server.encounter.ActorHistoryChecks;
import cc.sighs.tactiweave.platform.server.encounter.DefaultInteractionChecks;
import cc.sighs.tactiweave.platform.server.encounter.GateMeleeChecks;
import cc.sighs.tactiweave.platform.server.encounter.MeleeAdapterChecks;
import cc.sighs.tactiweave.platform.server.encounter.MobRangedApproachChecks;
import cc.sighs.tactiweave.platform.server.encounter.MobStandardizationChecks;
import cc.sighs.tactiweave.platform.server.encounter.TacticalEffectChecks;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

/** Present only on the automated GameTest classpath, never in the published mod. */
@Mod("tactiweave")
public final class GameTestBootstrap {
    public GameTestBootstrap(IEventBus bus) {
        cc.sighs.tactiweave.platform.server.character.PlayerCharacterChecks.registerPolicy();
        cc.sighs.tactiweave.platform.server.encounter.ParticipantEffectsChecks.register(bus);
        ArcheryExtension.register();
        AbilityPageChecks.register();
        MobAbilityChecks.register();
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization_automatic", () -> MobStandardizationChecks::automatic);
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization_miss", () -> MobStandardizationChecks::miss);
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization_approach", () -> MobRangedApproachChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization_revoked", () -> MobRangedApproachChecks::revoked);
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization_external", () -> MobStandardizationChecks::external);
        LocalTimeGameTests.TEST_FUNCTIONS.register("ghast_numerical_miss", () -> MobStandardizationChecks::ghastMiss);
        LocalTimeGameTests.TEST_FUNCTIONS.register("ghast_numerical_death", () -> MobStandardizationChecks::ghastDeath);
        LocalTimeGameTests.TEST_FUNCTIONS.register("ghast_numerical_absorption", () -> MobStandardizationChecks::ghastAbsorption);
        LocalTimeGameTests.TEST_FUNCTIONS.register("ghast_numerical_cancel", () -> MobStandardizationChecks::ghastCancel);
        LocalTimeGameTests.TEST_FUNCTIONS.register("ghast_numerical_shield", () -> MobStandardizationChecks::ghastShield);
        LocalTimeGameTests.TEST_FUNCTIONS.register("ghast_numerical", () -> MobStandardizationChecks::ghast);
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization", () -> MobStandardizationChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("mob_standardization_held", () -> MobStandardizationChecks::held);
        LocalTimeGameTests.TEST_FUNCTIONS.register("classical_sleep", () -> ClassicalSleepChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("classical_camping", () -> ClassicalSleepChecks::camp);
        LocalTimeGameTests.TEST_FUNCTIONS.register("classical_combat", () -> GateMeleeChecks::classical);
        LocalTimeGameTests.TEST_FUNCTIONS.register("gate_melee", () -> GateMeleeChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("gate_cow", () -> GateMeleeChecks::cow);
        LocalTimeGameTests.TEST_FUNCTIONS.register("default_interactions", () -> DefaultInteractionChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("actor_history", () -> ActorHistoryChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("gate_melee_approach", () -> GateMeleeChecks::approach);
        MeleeAdapterChecks.register();
        TacticalEffectChecks.register();
        EffectReactionChecks.register();
        cc.sighs.tactiweave.compat.CombatStructureChecks.register();
        LocalTimeGameTests.TEST_FUNCTIONS.register("combat_structure", () -> cc.sighs.tactiweave.compat.CombatStructureChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register("creeper_effect", () -> CreeperEffectChecks::run);
        LocalTimeGameTests.TEST_FUNCTIONS.register(bus);
    }
}
