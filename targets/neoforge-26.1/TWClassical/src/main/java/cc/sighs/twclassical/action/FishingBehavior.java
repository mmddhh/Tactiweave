package cc.sighs.twclassical.action;

import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;

/** Cast and retrieve are distinct commands. Waiting never guarantees a catch. */
public final class FishingBehavior extends VanillaBehaviors.Interaction {
    private final boolean retrieve;
    public FishingBehavior(AbilityDefinition definition, boolean retrieve) {
        super(definition);
        this.retrieve=retrieve;
    }
    public boolean supportsItem(ItemStack stack) { return stack.is(Items.FISHING_ROD); }
    public GrantEvidence source(LiveActorContext actor,ActionIntent.Hand hand) {
        if (!(actor.body() instanceof ServerPlayer p) || (p.fishing!=null)!=retrieve) return null;
        return super.source(actor,hand);
    }
    protected String unavailableFacts(LiveActorContext actor,ActionIntent i,StateView s) {
        var p = actor.requirePlayer();
        if (!retrieve) return null;
        var facts = actor.requireFacts();
        if (!facts.ownsProjectile(p,p.fishing)) return "fishing hook has no verified cast";
        var caught=p.fishing.getHookedIn();
        if (caught!=null && (caught instanceof net.minecraft.world.entity.player.Player
            || !s.id().equals(facts.encounterAtBlock(p.level(),caught.blockPosition())))) return "hooked entity outside retrieval permission";
        return null;
    }
    public boolean canExecute(ServerPlayer p,ActionIntent i,Vec3 feet) {
        return retrieve ? p.fishing!=null && p.fishing.distanceToSqr(p)<=1024 : feet.distanceToSqr(hit(i).getLocation())<=36;
    }
    public void prepare(ActionExecutionCoordinator a,ServerPlayer p,ActionExecutionCoordinator.Execution e) {
        super.prepare(a,p,e);
        if (retrieve) {
            for(var pos:net.minecraft.core.BlockPos.betweenClosed(p.fishing.getBoundingBox().inflate(1))) TacticalImpact.authorize(p,pos);
        }
    }
    protected InteractionResult invoke(ServerPlayer p,ActionIntent i) { throw new IllegalStateException("bound fishing action required"); }
    protected InteractionResult invoke(ServerPlayer p,ActionExecutionCoordinator.Execution e) {
        var root=e.snapshot();
        try(var launch=new TacticalLaunchContext(p.getUUID(),root.encounterId(),e.actionOperation(),null,null,root.operationId(),root.intent())) {
            return p.gameMode.useItem(p,p.level(),stack(p,root.intent()),hand(root.intent()));
        }
    }
    public String unavailable(ServerPlayer p, ActionIntent i, StateView s) {
        if (!retrieve) return p.fishing==null?null:"retrieve existing hook before casting";
        if (p.fishing==null || !p.fishing.getUUID().equals(i.target().entity()) || p.fishing.getOwner()!=p)
            return "selected fishing hook replaced";
        return null;
    }

}
