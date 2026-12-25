package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.math.BlockPos;

/**
 * Tracks movements the executor gave up on, timed out on, or returned FAILED for.
 * Replanning from the same spot would otherwise pick the same edge forever.
 * Penalties escalate with repeated failures: 40 -> 400 -> 2000.
 * Never infinite: if an edge is the only way, it is still the only way.
 */
public final class FailedMoves {

    /** How long a failure is remembered, counted from the last failure. */
    public static final long MEMORY_MS = 30_000L;
    public static final double FIRST = 40;
    public static final double SECOND = 400;
    public static final double THIRD = 2000;

    private static final int MAX_ENTRIES = 512;

    private final List<long[]> fails = new ArrayList<>(); // {srcLong, destLong, count, expiry}
    private Object world;

    /**
     * Records a failed move. Same src entries have their expiry refreshed while
     * the matching (src, dest) escalates its failure count.
     */
    public synchronized void record(BlockPos src, BlockPos dest, Object world, long now) {
        sameWorld(world);
        if (src == null || dest == null) {
            return;
        }
        long from = src.asLong();
        long to = dest.asLong();
        long[] matched = null;
        for (long[] f : fails) {
            if (f[0] != from) {
                continue;
            }
            if (f[1] == to) {
                // An expired entry that is still sitting here starts over.
                f[2] = f[3] <= now ? 1 : f[2] + 1;
                matched = f;
            } else if (f[3] > now) {
                // Another destination from the same source keeps the source memory alive.
                f[3] = now + MEMORY_MS;
            }
        }
        if (matched == null) {
            matched = new long[]{from, to, 1, now + MEMORY_MS};
            fails.add(matched);
        }
        matched[3] = now + MEMORY_MS;
        prune(now);
    }

    public synchronized Snapshot snapshot(Object world, long now) {
        sameWorld(world);
        prune(now);
        if (fails.isEmpty()) {
            return Snapshot.NONE;
        }
        int n = fails.size();
        long[] src = new long[n];
        long[] dest = new long[n];
        double[] cost = new double[n];
        for (int i = 0; i < n; i++) {
            long[] f = fails.get(i);
            src[i] = f[0];
            dest[i] = f[1];
            cost[i] = penaltyFor(f[2]);
        }
        return new Snapshot(src, dest, cost);
    }

    public static double penaltyFor(long count) {
        return count >= 3 ? THIRD : count == 2 ? SECOND : FIRST;
    }

    public synchronized void clear() {
        fails.clear();
        world = null;
    }

    private void sameWorld(Object world) {
        if (world != this.world) {
            fails.clear();
            this.world = world;
        }
    }

    private void prune(long now) {
        fails.removeIf(f -> f[3] <= now);
        while (fails.size() > MAX_ENTRIES) {
            int oldest = 0;
            for (int i = 1; i < fails.size(); i++) {
                if (fails.get(i)[3] < fails.get(oldest)[3]) {
                    oldest = i;
                }
            }
            fails.remove(oldest);
        }
    }

    public static final class Snapshot {

        public static final Snapshot NONE = new Snapshot(new long[0], new long[0], new double[0]);

        private final long[] src;
        private final long[] dest;
        private final double[] cost;

        private Snapshot(long[] src, long[] dest, double[] cost) {
            this.src = src;
            this.dest = dest;
            this.cost = cost;
        }

        public double penalty(int x, int y, int z, int destX, int destY, int destZ) {
            if (src.length == 0) {
                return 0;
            }
            long from = BlockPos.asLong(x, y, z);
            long to = BlockPos.asLong(destX, destY, destZ);
            for (int i = 0; i < src.length; i++) {
                if (src[i] == from && dest[i] == to) {
                    return cost[i];
                }
            }
            return 0;
        }

        public boolean isEmpty() {
            return src.length == 0;
        }

        public int size() {
            return src.length;
        }
    }
}
