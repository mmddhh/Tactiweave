package cc.sighs.tactiweave.platform.server.effect.vanilla;

import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.LivingEntity;

/** Server-side semantic selection. Selecting an adapter never grants world execution authority. */
public final class EffectAdapters {
    @FunctionalInterface
    public interface Tick {
        Tick NONE = (level, actor, effect, ticks) -> true;
        Tick NEEDS_ADAPTER = (level, actor, effect, ticks) -> true;
        boolean apply(ServerLevel level, LivingEntity actor, MobEffectInstance effect, int ticks);
    }
    public record Adapter(String id, int version, Predicate<MobEffect> matches, Set<String> overrides, Tick tick) {
        public Adapter {
            FactKey.requireId(id); Objects.requireNonNull(matches); Objects.requireNonNull(tick);
            overrides = Set.copyOf(overrides); overrides.forEach(FactKey::requireId);
            if (version < 1 || overrides.contains(id)) throw new IllegalArgumentException("effect adapter identity");
        }
    }
    private static final Map<String, Adapter> entries = new LinkedHashMap<>();
    private static final Map<String, Integer> roundPeriods = new LinkedHashMap<>();

    /** Base period of a one-point CombatNexus round settlement, before amplifier scaling. */
    public static synchronized void registerRoundPeriod(String effect, int ticks) {
        FactKey.requireId(effect);
        if (ticks < 1 || frozen || roundPeriods.size() >= 128 || roundPeriods.putIfAbsent(effect, ticks) != null)
            throw new IllegalStateException("Invalid or duplicate round effect period: " + effect);
    }

    static int roundPeriod(String effect) { return roundPeriods.getOrDefault(effect, 0); }

    private static boolean frozen;
    private static final Adapter BASIC = new Adapter("dndturn:basic_effect", 1, e -> true, Set.of(), Tick.NONE);
    private static final Adapter UNKNOWN = new Adapter("dndturn:unadapted_effect", 1, e -> true, Set.of(), Tick.NEEDS_ADAPTER);
    private EffectAdapters() {}
    public static synchronized void register(Adapter adapter) {
        Objects.requireNonNull(adapter);
        if (frozen || entries.size() >= 128 || entries.containsKey(adapter.id()))
            throw new IllegalStateException("effect registration closed, full or duplicate");
        entries.put(adapter.id(), adapter);
    }
    public static synchronized void freeze() {
        for (var adapter : entries.values()) for (String overridden : adapter.overrides())
            if (!entries.containsKey(overridden) || entries.get(overridden).overrides().contains(adapter.id()))
                throw new IllegalStateException("invalid effect override: " + adapter.id());
        for (var effect : net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT) resolve(effect);
        frozen = true;
    }
    public static Adapter resolve(MobEffect effect) {
        var matches = entries.values().stream().filter(a -> a.matches().test(effect)).toList();
        var winners = matches.stream().filter(a -> matches.stream().noneMatch(b -> b.overrides().contains(a.id()))).toList();
        if (matches.isEmpty()) return basic(effect) ? BASIC : UNKNOWN;
        if (winners.size() != 1) throw new IllegalStateException("ambiguous effect adapters");
        return winners.getFirst();
    }
    private static boolean basic(MobEffect effect) {
        // Reflection classifies implementations; it never executes callbacks to discover their behavior.
        for (var method : effect.getClass().getMethods()) {
            if (Set.of("applyEffectTick", "applyInstantenousEffect", "shouldApplyEffectTickThisTick",
                    "onEffectStarted", "onEffectAdded", "onMobHurt", "onMobRemoved").contains(method.getName())
                    && method.getDeclaringClass() != MobEffect.class) return false;
        }
        return true;
    }
    public static boolean supported(MobEffectInstance effect) {
        var value=effect.getEffect().value();
        if (resolve(value).tick()==Tick.NEEDS_ADAPTER) return false;
        // A periodic declaration is not authority for hurt/death/start world callbacks.
        for (var method:value.getClass().getMethods())
            if (Set.of("onMobHurt", "onMobRemoved", "onEffectStarted", "onEffectAdded").contains(method.getName())
                && method.getDeclaringClass()!=MobEffect.class
                && !(value==MobEffects.ABSORPTION.value() && method.getName().equals("onEffectStarted"))) return false;
        return true;
    }
    static boolean apply(Adapter adapter, ServerLevel level, LivingEntity actor, MobEffectInstance effect, int ticks) {
        return adapter.tick().apply(level, actor, effect, ticks);
    }
}
