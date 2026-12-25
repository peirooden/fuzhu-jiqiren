package com.autobridge.core;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 建筑施工期间由寻路执行器临时放置的垫脚/搭桥方块记录器。
 *
 * <p>只在建筑施工任务启用时记录；建筑全部完成后由 BuildController 统一按放置逆序回收，
 * 不会记录或拆除蓝图正式方块。</p>
 */
public final class TemporaryBlockTracker {

    private static final LinkedHashMap<Long, BlockPos> PLACED = new LinkedHashMap<>();
    private static boolean recording = false;

    private TemporaryBlockTracker() {
    }

    public static void begin() {
        PLACED.clear();
        recording = true;
    }

    public static List<BlockPos> stopAndSnapshot() {
        recording = false;
        List<BlockPos> snapshot = new ArrayList<>(PLACED.values());
        PLACED.clear();
        return snapshot;
    }

    /** 取走自上次 drain 以来新记录的方块，但保持 recording 状态（清理途中寻路新垫的方块也要继续回收）。 */
    public static List<BlockPos> drain() {
        List<BlockPos> snapshot = new ArrayList<>(PLACED.values());
        PLACED.clear();
        return snapshot;
    }

    public static void end() {
        recording = false;
        PLACED.clear();
    }

    public static void record(BlockPos pos) {
        if (!recording || pos == null) {
            return;
        }
        PLACED.putIfAbsent(pos.asLong(), pos.toImmutable());
    }

    public static boolean isRecording() {
        return recording;
    }
}
