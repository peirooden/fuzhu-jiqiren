package com.autobridge.path.search;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.util.math.BlockPos;

import com.autobridge.path.model.ActionCosts;
/**
 * 近期失败移动的短期记忆（线程安全）。
 *
 * <p>执行器在跑酷坠落/助跑不足、放置超时或反复振荡时登记失败的边或放置点；搜索端读取后
 * 对第一次失败加高额代价，第二次失败在冷却期内直接禁用。这样即使权重仍偏向该动作，
 * 也不会在同一个不可行位置无限重算、重复尝试。
 */
public final class MoveRiskMemory {

    /** 失败记忆有效期（毫秒）。过期后允许重新尝试。 */
    public static final long TTL_MILLIS = 30_000L;

    /** 第一次失败附加的代价（tick）：明显高于绕路代价，但无替代路线时仍可能选中。 */
    public static final double FIRST_FAILURE_PARKOUR_PENALTY = 80.0D;
    public static final double FIRST_FAILURE_PLACE_PENALTY = 100.0D;

    private enum Kind {
        PARKOUR,
        PLACE
    }

    private record Key(Kind kind, long from, long to) {
    }

    private static final class Entry {
        int failures;
        long expiresAt;
    }

    private static final ConcurrentHashMap<Key, Entry> ENTRIES = new ConcurrentHashMap<>();

    private MoveRiskMemory() {
    }

    public static double parkourPenalty(BlockPos from, BlockPos to) {
        return penalty(Kind.PARKOUR, from, to, FIRST_FAILURE_PARKOUR_PENALTY);
    }

    public static double placePenalty(BlockPos support) {
        return penalty(Kind.PLACE, support, support, FIRST_FAILURE_PLACE_PENALTY);
    }

    public static void recordParkourFailure(BlockPos from, BlockPos to) {
        record(Kind.PARKOUR, from, to);
    }

    public static void recordPlaceFailure(BlockPos support) {
        record(Kind.PLACE, support, support);
    }

    public static void recordParkourSuccess(BlockPos from, BlockPos to) {
        if (from != null && to != null) {
            ENTRIES.remove(new Key(Kind.PARKOUR, from.asLong(), to.asLong()));
        }
    }

    public static void recordPlaceSuccess(BlockPos support) {
        if (support != null) {
            ENTRIES.remove(new Key(Kind.PLACE, support.asLong(), support.asLong()));
        }
    }

    private static double penalty(Kind kind, BlockPos a, BlockPos b, double firstPenalty) {
        if (a == null || b == null) {
            return 0.0D;
        }
        Key key = new Key(kind, a.asLong(), b.asLong());
        Entry entry = ENTRIES.get(key);
        if (entry == null) {
            return 0.0D;
        }
        long now = System.currentTimeMillis();
        if (entry.expiresAt <= now) {
            ENTRIES.remove(key, entry);
            return 0.0D;
        }
        if (entry.failures >= 2) {
            return ActionCosts.COST_INF;
        }
        return firstPenalty;
    }

    private static void record(Kind kind, BlockPos a, BlockPos b) {
        if (a == null || b == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Key key = new Key(kind, a.asLong(), b.asLong());
        ENTRIES.compute(key, (k, old) -> {
            Entry entry = old;
            if (entry == null || entry.expiresAt <= now) {
                entry = new Entry();
                entry.failures = 0;
            }
            entry.failures++;
            entry.expiresAt = now + TTL_MILLIS;
            return entry;
        });
        if (ENTRIES.size() > 256) {
            prune(now);
        }
    }

    private static void prune(long now) {
        Iterator<Map.Entry<Key, Entry>> it = ENTRIES.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expiresAt <= now) {
                it.remove();
            }
        }
    }
}
