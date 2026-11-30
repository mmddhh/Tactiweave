package cc.sighs.twclassical;

import cc.sighs.tactiweave.domain.ability.*;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.actor.ActorPersistentState;
import cc.sighs.tactiweave.domain.actor.ActorStates;
import cc.sighs.tactiweave.domain.character.Ability;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.fact.RuleFacts;
import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.platform.server.character.CharacterResources;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;
import cc.sighs.tactiweave.platform.server.runtime.ServerRuntime;
import java.util.*;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** Each upcast choice binds its slot before the submitted plan can approach its target. */
final class HealingWord extends MinecraftAbilityAdapter {
    private static final int RANGE = 12;
    static final String DISCIPLE = "twclassical:disciple_of_life";
    private static final Set<String> CLASSES = Set.of("dndturn:bard", "dndturn:cleric", "dndturn:druid");
    private final int rank;
    private final String pool;
    private static String id(int rank) { return "twclassical:healing_word_" + rank; }
    private HealingWord(int rank) {
        super(new AbilityDefinition(id(rank), 1, "Healing Word (" + rank + ")", ActionIntent.Capability.USE_ITEM,
                Set.of(ActionIntent.TargetKind.SELF, ActionIntent.TargetKind.ENTITY), AbilityDefinition.Activation.MANUAL,
                ActionCost.BONUS, RuleFacts.AVAILABILITY, id(rank), AbilityDefinition.TargetPolicy.NATIVE_INTERACTION,
                AbilityDefinition.Learning.PREPARED));
        this.rank = rank;
        this.pool = "twclassical:spell_slot_" + rank;
    }
    static void register() {
        var disciple = new AbilityDefinition(DISCIPLE, 1, "Disciple of Life", ActionIntent.Capability.USE_ITEM,
            Set.of(ActionIntent.TargetKind.SELF), AbilityDefinition.Activation.CONTINUOUS, ActionCost.FREE,
            new cc.sighs.tactiweave.domain.fact.ReadContract(Set.of(RuleFacts.SOURCE_VALID)), DISCIPLE,
            AbilityDefinition.TargetPolicy.NATIVE_INTERACTION, AbilityDefinition.Learning.IMMEDIATE);
        cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry.registerContinuous(disciple,
            new ContinuousAbilities.Contribution(List.of(), List.of()));
        for (int rank = 1; rank <= 9; rank++) {
            var spell = new HealingWord(rank);
            AbilityExecutors.register(spell.definition(), spell, spell);
        }
        NeoForge.EVENT_BUS.addListener(HealingWord::commands);
    }
    private static void commands(RegisterCommandsEvent event) {
        var spells = Commands.literal("spells");
        for (boolean prepare : List.of(true, false))
            spells.then(Commands.literal(prepare ? "prepare" : "unprepare").then(Commands.literal("healing_word")
                    .executes(c -> configure(c.getSource().getPlayerOrException(), prepare))));
        event.getDispatcher().register(Commands.literal("tactiweave").then(spells));
    }
    private static int configure(ServerPlayer player, boolean prepare) {
        var runtime = ServerRuntime.encounters(player.level().getServer());
        var actors = runtime.actorStates();
        var state = actors.state(player.getUUID());
        var sheet = state.persistent();
        if (runtime.isMember(player.getUUID()) || !sheet.character().created()
                || !CLASSES.contains(sheet.character().progression().classId())) {
            player.sendSystemMessage(Component.translatable("spell.twclassical.preparation_unavailable"));
            return 0;
        }
        var changes = new ArrayList<ActorStates.Change>();
        var prepared = new HashSet<>(sheet.prepared());
        for (int rank = 1; rank <= 9; rank++) {
            String ability = id(rank);
            var grant = sheet.grants().values().stream().filter(g -> g.ability().equals(ability)
                    && g.origin().equals("twclassical:spell_list")).findFirst().orElse(null);
            if (grant == null) continue;
            if (prepare) prepared.add(grant.id());
            else prepared.remove(grant.id());
        }
        if (!prepared.equals(sheet.prepared())) {
            changes.add(new ActorStates.Prepare(prepared));
            actors.command(actors.context(player), new ActorStates.Command(UUID.randomUUID(), player.getUUID(),
                    state.revision(), changes));
        }
        player.sendSystemMessage(Component.translatable(prepare ? "spell.twclassical.prepared" : "spell.twclassical.unprepared"));
        return 1;
    }
    public boolean supportsPersistentSource() { return true; }
    public boolean discoversNativeSources() { return false; }
    public GrantEvidence source(LiveActorContext actor, ActionIntent.Hand hand) { return null; }
    private LivingEntity target(LiveActorContext actor, ActionIntent intent) {
        if (intent.target().kind() == ActionIntent.TargetKind.SELF) return actor.body();
        return actor.level().getEntity(intent.target().entity()) instanceof LivingEntity living ? living : null;
    }
    public String unavailable(LiveActorContext actor, ActionIntent intent, StateView state) {
        if (!(actor.body() instanceof ServerPlayer player) || !actor.state().persistent().character().created()
                || !CLASSES.contains(actor.state().persistent().character().progression().classId()))
            return "class cannot cast Healing Word";
        var slot = new CharacterResources(player).pools().get(pool);
        if (slot == null || slot.available() == 0) return "spell slot unavailable";
        var target = target(actor, intent);
        return target != null && target.isAlive() && state.members().containsKey(target.getUUID()) ? null : "living participant required";
    }
    public boolean canExecute(LiveActorContext actor, ActionIntent intent, Vec3 feet) {
        var target = target(actor, intent);
        if (target == null) return false;
        if (target == actor.body()) return true;
        return inSight(actor, feet, target, RANGE);
    }
    static boolean inSight(LiveActorContext actor, Vec3 feet, LivingEntity target, double range) {
        if (feet.distanceToSqr(target.position()) > range * range) return false;
        var eye = feet.add(0, actor.body().getEyeHeight(), 0);
        return actor.level().clip(new ClipContext(eye, target.getEyePosition(), ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, actor.body())).getType() == HitResult.Type.MISS;
    }
    public int approachRadius() { return RANGE; }
    public cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry entityGeometry(LiveActorContext actor) {
        return new cc.sighs.tactiweave.platform.network.ActionProtocol.EntityGeometry(RANGE, 0, true);
    }
    public void start(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        var player = actor.requirePlayer();
        var target = target(actor, execution.snapshot().intent());
        if (target == null || !target.isAlive()) throw new IllegalStateException("healing target unavailable");
        actions.acceptWithResources(player, execution, Map.of(pool, 1));
        var character = actor.state().persistent().character();
        int hp = character.modifier(character.progression().classId().equals("dndturn:bard") ? Ability.CHA : Ability.WIS);
        if (ServerRuntime.encounters(player.level().getServer()).actorStates().snapshots().captureActor(actor)
                .abilities().stream().anyMatch(binding -> binding.id().equals(DISCIPLE))) hp += 2 + rank;
        var dice = new ArrayList<Integer>(2 * rank);
        for (int die = 0; die < 2 * rank; die++) dice.add(1 + player.getRandom().nextInt(4));
        actions.finishHealing(player, execution, target, dice, hp);
    }
    public void tick(ActionExecutionCoordinator actions, LiveActorContext actor, ActionExecutionCoordinator.Execution execution) {
        throw new IllegalStateException("instantaneous spell already resolved");
    }
}
