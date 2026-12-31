package cc.sighs.dndturn.platform.server.builtin.melee;

import cc.sighs.dndturn.platform.server.damage.DamageReceivers;
import cc.sighs.dndturn.platform.server.damage.MeleeAdapters;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.entity.ai.attributes.Attributes;
import cc.sighs.dndturn.domain.mob.DamagePacket;
import cc.sighs.dndturn.domain.mob.DamageType;
import cc.sighs.dndturn.domain.mob.MobDefinition;
import cc.sighs.dndturn.platform.server.runtime.ServerRuntime;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.entity.monster.zombie.Zombie;

/** Default Minecraft families and fallbacks installed by the composition root. */
public final class VanillaMeleeAdapters {
    private VanillaMeleeAdapters() {}
    public static void register() { receivers(); melee(); }
    private static void melee() {
        var registry = MeleeAdapters.server();
        registry.register(new MeleeAdapters.Attacker("dndturn:player_melee", 1, e -> e instanceof ServerPlayer));
        registry.register(new MeleeAdapters.Attacker("dndturn:zombie_melee", 1, e -> e instanceof Zombie));
        registry.register(new MeleeAdapters.Attacker("dndturn:undead_reach_weapon", 1,
                actor -> actor instanceof Zombie && actor.getMainHandItem().get(net.minecraft.core.component.DataComponents.ATTACK_RANGE) != null,
                actor -> actor.getAttributeValue(Attributes.ATTACK_DAMAGE), 1, java.util.Set.of("dndturn:zombie_melee")));
        registry.register(new MeleeAdapters.Attacker("dndturn:enderman_melee", 1,
            e -> e instanceof net.minecraft.world.entity.monster.EnderMan));
        registry.registerFallback(new MeleeAdapters.Attacker("dndturn:mob_melee", 1, e -> e instanceof Mob
                && !(e instanceof net.minecraft.world.entity.animal.camel.CamelHusk)
                && !(e instanceof net.minecraft.world.entity.animal.equine.ZombieHorse)
                && !(e instanceof net.minecraft.world.entity.monster.Shulker)
                && !(e instanceof net.minecraft.world.entity.monster.breeze.Breeze),
            e -> {
                var attribute = e.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
                return attribute == null ? 0.0 : Math.max(0, attribute.getValue());
            }));

        }
    private static void receivers() {
        var registry = DamageReceivers.server();
        registry.register(new DamageReceivers.Receiver() {
            public String id() { return "dndturn:player_receiver"; }
            public int version() { return 1; }
            public boolean matches(LivingEntity entity) { return entity instanceof ServerPlayer; }
            public boolean unawareOf(LivingEntity receiver, LivingEntity attacker) { return false; }
        });
        registry.register(new DamageReceivers.Receiver() {
            public String id() { return "dndturn:enderman_receiver"; }
            public void waterResponse(cc.sighs.dndturn.platform.server.entity.LiveActorContext victim,
                                      cc.sighs.dndturn.domain.encounter.StateView state) {
                cc.sighs.dndturn.platform.server.builtin.mob.MobSpecials.escapeWater(victim, state);
            }
            public int version() { return 1; }
            public boolean matches(LivingEntity entity) { return entity instanceof net.minecraft.world.entity.monster.EnderMan; }
            public boolean unawareOf(LivingEntity receiver, LivingEntity attacker) {
                return ((net.minecraft.world.entity.monster.EnderMan)receiver).getTarget() != attacker;
            }
        });
        registry.register(new DamageReceivers.Receiver() {
            public String id() { return "dndturn:zombie_receiver"; }
            public int version() { return 1; }
            public boolean matches(LivingEntity entity) { return entity instanceof Zombie; }
            public boolean unawareOf(LivingEntity receiver, LivingEntity attacker) {
                return ((Zombie)receiver).getTarget() != attacker;
            }
        });
        registry.register(new DamageReceivers.Receiver() {
            public String id() { return "dndturn:dividing_receiver"; }
            public int version() { return 1; }
            public boolean matches(LivingEntity entity) { return entity instanceof Slime; }
            public boolean unawareOf(LivingEntity receiver, LivingEntity attacker) {
                return ((Slime)receiver).getTarget() != attacker;
            }
            public List<UUID> replaceHit(LivingEntity receiver, LivingEntity attacker, UUID encounter,
                                         List<DamagePacket.Resolved> parts) {
                var parent = (Slime)receiver;
                if (parent.getSize() < 2 || parent.getHealth() < 10 || !parent.isAlive()
                        || !(parent.level() instanceof net.minecraft.server.level.ServerLevel level)
                        || parts.stream().noneMatch(part -> part.rolled() > 0 && (part.component().type() == DamageType.LIGHTNING
                        || part.component().type() == DamageType.SLASHING))) return List.of();
                var runtime = ServerRuntime.encounters(level.getServer());
                var def = runtime.actorStates().content().mob(encounter, parent);
                if (def == null || !def.passives().contains(MobDefinition.Trait.SPLIT)
                        || !encounter.equals(runtime.encounterOf(attacker.getUUID()))) return List.of();
                var region = runtime.state(encounter).region();
                var children = new java.util.ArrayList<Slime>(2);
                int hp = (int)parent.getHealth() / 2;
                for (int side : new int[]{-1, 1}) {
                    var child = parent.getType().create(level, net.minecraft.world.entity.EntitySpawnReason.TRIGGERED);
                    if (child == null) return List.of();
                    child.setSize(parent.getSize() / 2, true);
                    if (child.getMaxHealth() < hp) child.getAttribute(Attributes.MAX_HEALTH).setBaseValue(hp);
                    child.setHealth(hp);
                    child.snapTo(parent.getX() + side * parent.getBbWidth() / 4, parent.getY(), parent.getZ(),
                            parent.getYRot(), 0);
                    var body = child.getBoundingBox();
                    if (!level.hasChunksAt(net.minecraft.core.BlockPos.containing(body.minX, body.minY, body.minZ),
                            net.minecraft.core.BlockPos.containing(body.maxX, body.maxY, body.maxZ))
                            || !level.getWorldBorder().isWithinBounds(body)
                            || !region.containsPoint(child.getX(), child.getY(), child.getZ())
                            || level.getBlockCollisions(child, body).iterator().hasNext()) return List.of();
                    children.add(child);
                }
                for (var child : children) {
                    if (!level.addFreshEntity(child) || level.getEntity(child.getUUID()) != child)
                        throw new IllegalStateException("split spawn interrupted");
                    child.setTarget(attacker);
                    runtime.lifecycle().pullHostile(child);
                    if (!encounter.equals(runtime.encounterOf(child.getUUID())))
                        throw new IllegalStateException("split membership interrupted");
                }
                // Remove the live body. Slime.remove only creates native children on death.
                parent.discard();
                return children.stream().map(Slime::getUUID).toList();
            }
        });
        // Default support is independent of species and of attacker/AI registration.
        // Explicit registrations still resolve first, with their existing conflict checks.
        registry.registerFallback(new DamageReceivers.Receiver() {
            public String id() { return "dndturn:standard_living_receiver"; }
            public int version() { return 1; }
            public boolean matches(LivingEntity entity) { return true; }
            public boolean unawareOf(LivingEntity receiver, LivingEntity attacker) {
                return receiver instanceof Mob mob && mob.getTarget() != attacker;
            }
        });

        }
}
