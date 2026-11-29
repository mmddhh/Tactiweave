package cc.sighs.twclassical.action;

import cc.sighs.tactiweave.platform.server.action.*;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.encounter.StateView;

import cc.sighs.tactiweave.domain.action.ActionIntent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;

/** Aimed use, including empty terrain. Launch acceptance costs one action; contact is a child effect. */
public final class ThrownItemBehavior extends VanillaBehaviors.Interaction {
    private final Item item;
    public ThrownItemBehavior(AbilityDefinition definition, Item item) {
        super(definition); this.item=item;
    }
    public boolean supportsItem(ItemStack stack) { return item == Items.EGG ? stack.getItem() instanceof EggItem
            : item == Items.EXPERIENCE_BOTTLE ? stack.getItem() instanceof ExperienceBottleItem
            : item == Items.SPLASH_POTION && stack.getItem() instanceof SplashPotionItem; }
    public String unavailable(ServerPlayer p,ActionIntent i,StateView s) {
        if (!supportsItem(stack(p,i))) return "selected throwable changed";
        if (item==Items.SPLASH_POTION) {
            var contents=stack(p,i).get(DataComponents.POTION_CONTENTS);
            if (contents==null || !contents.hasEffects()) return "water splash needs a separate block-effect adapter";
            for (var effect:contents.getAllEffects())
                if (effect.getEffect().value().isInstantenous()
                    && effect.getEffect().value()!=net.minecraft.world.effect.MobEffects.INSTANT_HEALTH.value()
                    && effect.getEffect().value()!=net.minecraft.world.effect.MobEffects.INSTANT_DAMAGE.value()
                    && effect.getEffect().value()!=net.minecraft.world.effect.MobEffects.SATURATION.value())
                    return "potion effect requires a dedicated impact adapter";
        }
        return null;
    }
    public boolean canExecute(ServerPlayer p,ActionIntent i,Vec3 feet) {
        if (i.target().entity()!=null) {
            var target=p.level().getEntity(i.target().entity());
            return target!=null && feet.distanceToSqr(target.position())<=36;
        }
        return feet.distanceToSqr(hit(i).getLocation())<=36;
    }
    protected net.minecraft.world.InteractionResult invoke(ServerPlayer p,ActionIntent i) { throw new IllegalStateException("bound launch required"); }
    protected net.minecraft.world.InteractionResult invoke(ServerPlayer p,ActionExecutionCoordinator.Execution e) {
        var r=e.snapshot();
        try (var launch=new TacticalLaunchContext(p.getUUID(),r.encounterId(),e.actionOperation(),null,null,r.operationId(),r.intent())) {
            return p.gameMode.useItem(p,p.level(),stack(p,r.intent()),hand(r.intent()));
        }
    }
}
