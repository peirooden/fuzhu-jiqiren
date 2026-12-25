package com.autobridge.path.movement;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.math.BlockPos;

/**
 * Tracks movements a swimmer got pinned on. The planner does not model the
 * coasting box clipping a neighbour, so without this it would plan the same
 * move again and pin again shortly after. For a little while that move is
 * penalized enough that a detour wins.
 */
public final class SwimStalls {

    /** Long enough to get well past the spot, short enough that bad luck comes back. */
    public static final long MEMORY_MS = 30_000L;
    /** Outbids a diagonal swim (~10 ticks) or going around it (~14). */
    public static final double PENALTY = 40;

    private static final int MAX_ENTRIES = 512;

    private final List<long[]> stalls = new ArrayList<>(); // {srcLong, destLong, expiry}
    private Object world;

    /** world is anything that changes identity with the dimension (the client level does). */
    public synchronized void record(BlockPos src, BlockPos dest, Object world, long now) {
        sameWorld(world);
        if (src == null || dest == null) {
            return;
        }
        long from = src.asLong();
        long to = dest.asLong();
        stalls.removeIf(s -> s[0] == from && s[1] == to);
        stalls.add(new long[]{from, to, now + MEMORY_MS});
        prune(now);
    }

    public synchronized Snapshot snapshot(Object world, long now) {
        sameWorld(world);
        prune(now);
        if (stalls.isEmpty()) {
            return Snapshot.NONE;
        }
        int n = stalls.size();
        long[] src = new long[n];
        long[] dest = new long[n];
        for (int i = 0; i < n; i++) {
            long[] s = stalls.get(i);
            src[i] = s[0];
            dest[i] = s[1];
        }
        return new Snapshot(src, dest);
    }

    public synchronized void clear() {
        stalls.clear();
        world = null;
    }

    private void sameWorld(Object world) {
        if (world != this.world) {
            // New dimension (or new world entirely): old coordinates mean nothing here.
            stalls.clear();
            this.world = world;
        }
    }

    private void prune(long now) {
        stalls.removeIf(s -> s[2] <= now);
        while (stalls.size() > MAX_ENTRIES) {
            int oldest = 0;
            for (int i = 1; i < stalls.size(); i++) {
                if (stalls.get(i)[2] < stalls.get(oldest)[2]) {
                    oldest = i;
                }
            }
            stalls.remove(oldest);
        }
    }

    public static final class Snapshot {

        public static final Snapshot NONE = new Snapshot(new long[0], new long[0]);

        private final long[] src;
        private final long[] dest;

        private Snapshot(long[] src, long[] dest) {
            this.src = src;
            this.dest = dest;
        }

        public double penalty(int x, int y, int z, int destX, int destY, int destZ) {
            if (src.length == 0) {
                return 0;
            }
            long from = BlockPos.asLong(x, y, z);
            long to = BlockPos.asLong(destX, destY, destZ);
            for (int i = 0; i < src.length; i++) {
                if (src[i] == from && dest[i] == to) {
                    return PENALTY;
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
