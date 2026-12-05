package cc.sighs.tactiweave.domain.character;

/** Pure 5e level and proficiency rules. */
public final class DndLeveling {
    public static final int MAX_LEVEL = 20;

    private DndLeveling() {}

    public static int clampLevel(int level) {
        return Math.max(1, Math.min(MAX_LEVEL, level));
    }

    public static int proficiencyBonus(int level) {
        return 2 + (clampLevel(level) - 1) / 4;
    }
}
