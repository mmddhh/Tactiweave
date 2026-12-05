package cc.sighs.tactiweave.platform.server.character;

import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

/** The spendable bar includes XP granted before character creation and excludes spent enchantment levels. */
public final class NativeExperience {
    private NativeExperience() {}

    private static long start(int level) {
        long l = level;
        if (l <= 16) return l * (l + 6);
        if (l <= 31) return (5 * l * l - 81 * l + 720) / 2;
        return Math.addExact(Math.multiplyExact(l, 9 * l - 325), 4440) / 2;
    }

    public static long balance(ServerPlayer player) {
        return Math.addExact(start(player.experienceLevel),
            Math.round((double) player.experienceProgress * player.getXpNeededForNextLevel()));
    }

    private static CompoundTag receipts(ServerPlayer player) {
        var data = player.getPersistentData();
        var persisted = data.contains(Player.PERSISTED_NBT_TAG) ? data.getCompound(Player.PERSISTED_NBT_TAG).orElseThrow() : new CompoundTag();
        data.put(Player.PERSISTED_NBT_TAG, persisted);
        String key = "tactiweave:experience";
        var receipts = persisted.contains(key) ? persisted.getCompound(key).orElseThrow() : new CompoundTag();
        persisted.put(key, receipts);
        return receipts;
    }

    /** Milestone evidence and the awarded points are saved together with the player. */
    public static boolean reward(ServerPlayer player, UUID operation, int points) {
        if (points <= 0) throw new IllegalArgumentException("invalid experience reward");
        var records = receipts(player);
        String key = operation.toString();
        if (recorded(records, key, points)) return false;
        player.giveExperiencePoints(points);
        records.putInt(key, points);
        return true;
    }

    private static boolean recorded(CompoundTag records, String key, int delta) {
        if (!records.contains(key)) return false;
        if (records.getInt(key).orElseThrow() != delta) throw new IllegalStateException("experience operation mismatch");
        return true;
    }

    record Debit(long revision, int cost) {
        Debit {
            if (revision < 0 || cost <= 0) throw new IllegalArgumentException("invalid experience debit");
        }
    }

    static Debit debit(ServerPlayer player, UUID operation) {
        var records = receipts(player);
        if (!records.contains(operation.toString())) return null;
        var tag = records.getCompound(operation.toString()).orElseThrow();
        return new Debit(tag.getLong("revision").orElseThrow(), tag.getInt("cost").orElseThrow());
    }

    static boolean canPay(ServerPlayer player, UUID operation, Debit expected) {
        var paid = debit(player, operation);
        if (paid != null && !paid.equals(expected)) throw new IllegalStateException("experience debit mismatch");
        return paid != null || balance(player) >= expected.cost();
    }

    static void confirmDebit(ServerPlayer player, UUID operation, Debit expected) {
        if (!canPay(player, operation, expected)) throw new IllegalStateException("insufficient Minecraft experience for recorded upgrade");
        if (debit(player, operation) != null) return;
        long remaining = balance(player) - expected.cost();
        int low = 0, high = player.experienceLevel;
        while (low < high) {
            int mid = low + (high - low + 1) / 2;
            if (start(mid) <= remaining) low = mid;
            else high = mid - 1;
        }
        player.setExperienceLevels(low);
        player.setExperiencePoints(Math.toIntExact(remaining - start(low)));
        player.totalExperience = Math.max(0, player.totalExperience - expected.cost());
        var tag = new CompoundTag();
        tag.putLong("revision", expected.revision());
        tag.putInt("cost", expected.cost());
        receipts(player).put(operation.toString(), tag);
    }
}
