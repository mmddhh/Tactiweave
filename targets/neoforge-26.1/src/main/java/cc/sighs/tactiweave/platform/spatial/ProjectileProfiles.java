package cc.sighs.tactiweave.platform.spatial;

import cc.sighs.tactiweave.domain.fact.FactKey;
import java.util.HashMap;
import java.util.Map;

/** Content-owned nominal flight parameters. Native launch and impact retain world authority. */
public final class ProjectileProfiles {
    public enum Model { ARROW, CROSSBOW, THROWABLE, FISHING }
    public record Profile(double speed, double gravity, float pitchOffset, Model model) {
        public Profile {
            if (model == null || !Double.isFinite(speed) || speed <= 0 || speed > 16
                    || !Double.isFinite(gravity) || gravity < 0 || gravity > 1
                    || !Float.isFinite(pitchOffset) || Math.abs(pitchOffset) > 90)
                throw new IllegalArgumentException("invalid projectile preview profile");
        }
        public boolean throwable() { return model == Model.THROWABLE; }
    }
    private static final Map<String, Profile> values = new HashMap<>();
    private ProjectileProfiles() {}
    public static synchronized void register(String id, Profile profile) {
        FactKey.requireId(id);
        if (values.size() >= 256 || values.putIfAbsent(id, java.util.Objects.requireNonNull(profile)) != null)
            throw new IllegalStateException("projectile profile duplicate or capacity exceeded");
    }
    public static synchronized Profile get(String id) { return values.get(id); }
    public static boolean contains(String id) { return get(id) != null; }
}
