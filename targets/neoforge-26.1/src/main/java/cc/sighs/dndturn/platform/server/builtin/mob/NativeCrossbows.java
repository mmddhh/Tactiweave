package cc.sighs.dndturn.platform.server.builtin.mob;

import cc.sighs.dndturn.domain.mob.MobAction;
import cc.sighs.dndturn.platform.server.damage.RangedAdapters;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ChargedProjectiles;

/** One native ordinary arrow. The no-item-cost mob policy owns neither a player stack nor a magazine. */
final class NativeCrossbows {
    private NativeCrossbows() {}

    static boolean matches(MobAction action) {
        return action.kind() == MobAction.Kind.ATTACK && action.id().equals("crossbow");
    }

    static void register() {
        RangedAdapters.register(new RangedAdapters.Adapter("dndturn:mob_crossbow", 1, Items.CROSSBOW,
                actor -> actor.body() instanceof Pillager || actor.body() instanceof Piglin,
                (actor, target) -> {
                    var body = actor.body();
                    var hand = body.getMainHandItem().is(Items.CROSSBOW)
                            ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
                    var weapon = body.getItemInHand(hand).copy();
                    if (!(weapon.getItem() instanceof CrossbowItem crossbow) || CrossbowItem.isCharged(weapon))
                        throw new IllegalStateException("crossbow changed");
                    weapon.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.of(new ItemStackTemplate(Items.ARROW)));
                    crossbow.performShooting(actor.level(), body, hand, weapon, 1.6F, 1.0F, target);
                }));
    }
}
