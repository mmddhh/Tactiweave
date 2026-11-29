package cc.sighs.tactiweave.domain.character;

/** Pure 5e level, experience and proficiency rules. */
public final class DndLeveling {
    public static final int MAX_LEVEL = 20;

    private DndLeveling() {}

    public static int clampLevel(int level) {
        return Math.max(1, Math.min(MAX_LEVEL, level));
    }

    public static int clampExperience(int experience) {
        return Math.max(0, experience);
    }

    public static int addExperience(int current, int gained) {
        if (gained <= 0) return clampExperience(current);
        long total = (long) clampExperience(current) + gained;
        return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
    }

    public static int proficiencyBonus(int level) {
        return 2 + (clampLevel(level) - 1) / 4;
    }
}
