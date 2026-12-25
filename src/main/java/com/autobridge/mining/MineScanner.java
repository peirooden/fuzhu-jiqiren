package com.autobridge.mining;

import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * 区域目标扫描器：按区块 section 的调色板预筛（对齐 Baritone {@code FasterWorldScanner}），
 * 只对可能包含目标方块的 section 逐格检查，并按时间/块数预算分片推进，避免一次卡住主线程。
 *
 * <p>扫描任务覆盖 {@link MineArea} 的包围区块与相交 section；未加载区块在扫描到该任务时跳过，
 * 下一轮 {@link #reset()} 后会重新尝试。纯主线程使用（读取 {@link ClientWorld}）。</p>
 */
public final class MineScanner {

    private record SectionTask(int chunkX, int chunkZ, int sectionIndex, int sectionBottomY,
                              int localMinX, int localMinY, int localMinZ,
                              int localMaxX, int localMaxY, int localMaxZ) {
    }

    private final MineArea area;
    private final MineFilter filter;
    private final Predicate<BlockState> statePredicate;
    private final BlockPos.Mutable cursor = new BlockPos.Mutable();
    private final List<BlockPos> found = new ArrayList<>();

    private List<SectionTask> tasks;
    private int taskIndex;
    private int cursorX;
    private int cursorY;
    private int cursorZ;
    private boolean cursorActive;
    private long scanned;
    private long total;
    private boolean done;
    private boolean skippedUnloaded;
    private final int maxFound;
    private int originX;
    private int originY;
    private int originZ;
    private boolean originSet;

    public MineScanner(MineArea area, MineFilter filter, int maxFound) {
        this.area = area;
        this.filter = filter;
        this.statePredicate = state -> this.filter.matchesState(state);
        this.total = Math.max(0L, area.volume());
        this.maxFound = Math.max(1, maxFound);
        this.done = this.total == 0L;
    }

    /**
     * 推进扫描：最多扫描 {@code maxBlocks} 格或耗时达到 {@code budgetNanos}。
     *
     * @return 本次实际检查的格数
     */
    public int scan(ClientWorld world, long budgetNanos, int maxBlocks) {
        if (this.done || world == null) {
            return 0;
        }
        ensureTasks(world);
        if (this.tasks.isEmpty()) {
            this.done = true;
            return 0;
        }
        final long deadline = System.nanoTime() + Math.max(0L, budgetNanos);
        final int limit = Math.max(1, maxBlocks);
        int count = 0;
        while (this.taskIndex < this.tasks.size()) {
            if (this.found.size() >= this.maxFound) {
                // 本批已够 maxFound：只暂停输出，不把扫描标记为完成；
                // 调用方 drainFound() 后下一 tick 会从当前游标继续，保证区域能被完整扫完。
                return count;
            }
            SectionTask task = this.tasks.get(this.taskIndex);
            if (!world.getChunkManager().isChunkLoaded(task.chunkX(), task.chunkZ())) {
                this.skippedUnloaded = true;
                advanceTask();
                if (count >= limit || System.nanoTime() >= deadline) {
                    break;
                }
                continue;
            }
            WorldChunk chunk = world.getChunk(task.chunkX(), task.chunkZ());
            if (chunk == null) {
                advanceTask();
                continue;
            }
            ChunkSection[] sections = chunk.getSectionArray();
            if (task.sectionIndex() < 0 || task.sectionIndex() >= sections.length) {
                advanceTask();
                continue;
            }
            ChunkSection section = sections[task.sectionIndex()];
            if (section == null || section.isEmpty() || !section.hasAny(this.statePredicate)) {
                advanceTask();
                continue;
            }
            if (!this.cursorActive) {
                this.cursorX = task.localMinX();
                this.cursorY = task.localMinY();
                this.cursorZ = task.localMinZ();
                this.cursorActive = true;
            }
            int baseX = task.chunkX() << 4;
            int baseZ = task.chunkZ() << 4;
            while (this.cursorActive) {
                int wx = baseX + this.cursorX;
                int wy = task.sectionBottomY() + this.cursorY;
                int wz = baseZ + this.cursorZ;
                BlockState state = section.getBlockState(this.cursorX, this.cursorY, this.cursorZ);
                this.cursor.set(wx, wy, wz);
                if (this.filter.matches(world, this.cursor, state)) {
                    this.found.add(this.cursor.toImmutable());
                }
                this.scanned++;
                count++;
                if (!advanceCursor(task)) {
                    advanceTask();
                }
                if (this.found.size() >= this.maxFound) {
                    return count;
                }
                if (count >= limit || ((count & 63) == 0 && System.nanoTime() >= deadline)) {
                    if (this.taskIndex >= this.tasks.size()) {
                        this.done = true;
                    }
                    return count;
                }
            }
        }
        if (this.taskIndex >= this.tasks.size()) {
            this.done = true;
        }
        return count;
    }

    private boolean advanceCursor(SectionTask task) {
        this.cursorX++;
        if (this.cursorX > task.localMaxX()) {
            this.cursorX = task.localMinX();
            this.cursorZ++;
            if (this.cursorZ > task.localMaxZ()) {
                this.cursorZ = task.localMinZ();
                this.cursorY++;
                if (this.cursorY > task.localMaxY()) {
                    this.cursorActive = false;
                    return false;
                }
            }
        }
        return true;
    }

    private void advanceTask() {
        this.taskIndex++;
        this.cursorActive = false;
    }

    /**
     * 设置扫描起点（玩家当前位置）：区块任务按到该点的水平距离由近到远排序，
     * 区块内 section 按到该点 Y 的竖直距离由近到远排序（对齐 Baritone FasterWorldScanner 的
     * 环状从近到远 + section-1/section/section+1 顺序）。
     */
    public void setOrigin(BlockPos origin) {
        if (this.originSet || this.tasks != null || origin == null) {
            return;
        }
        this.originX = origin.getX();
        this.originY = origin.getY();
        this.originZ = origin.getZ();
        this.originSet = true;
    }

    private void ensureTasks(ClientWorld world) {
        if (this.tasks != null) {
            return;
        }
        List<SectionTask> built = new ArrayList<>();
        long taskVolume = 0L;
        int minChunkX = this.area.minX() >> 4;
        int maxChunkX = this.area.maxX() >> 4;
        int minChunkZ = this.area.minZ() >> 4;
        int maxChunkZ = this.area.maxZ() >> 4;
        int bottomY = world.getBottomY();
        int sectionCount = Math.max(1, world.getHeight() / 16);
        BlockPos center = this.area.center();
        final int ox = this.originSet ? this.originX : center.getX();
        final int oy = this.originSet ? this.originY : this.area.maxY();
        final int oz = this.originSet ? this.originZ : center.getZ();
        List<int[]> chunkCoords = new ArrayList<>();
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                chunkCoords.add(new int[]{cx, cz});
            }
        }
        chunkCoords.sort((a, b) -> {
            long dax = ((long) (a[0] << 4) + 8) - ox;
            long daz = ((long) (a[1] << 4) + 8) - oz;
            long dbx = ((long) (b[0] << 4) + 8) - ox;
            long dbz = ((long) (b[1] << 4) + 8) - oz;
            return Long.compare(dax * dax + daz * daz, dbx * dbx + dbz * dbz);
        });
        for (int[] chunkCoord : chunkCoords) {
            int cx = chunkCoord[0];
            int cz = chunkCoord[1];
            int baseX = cx << 4;
            int baseZ = cz << 4;
            int localMinX = Math.max(0, this.area.minX() - baseX);
            int localMaxX = Math.min(15, this.area.maxX() - baseX);
            int localMinZ = Math.max(0, this.area.minZ() - baseZ);
            int localMaxZ = Math.min(15, this.area.maxZ() - baseZ);
            if (localMinX > localMaxX || localMinZ > localMaxZ) {
                continue;
            }
            List<Integer> sectionIndices = new ArrayList<>();
            for (int sectionIndex = 0; sectionIndex < sectionCount; sectionIndex++) {
                int sectionBottom = bottomY + sectionIndex * 16;
                int sectionTop = sectionBottom + 15;
                if (sectionTop < this.area.minY() || sectionBottom > this.area.maxY()) {
                    continue;
                }
                sectionIndices.add(sectionIndex);
            }
            sectionIndices.sort((a, b) -> {
                int ay = bottomY + a * 16 + 8;
                int by = bottomY + b * 16 + 8;
                int da = Math.abs(ay - oy);
                int db = Math.abs(by - oy);
                return Integer.compare(da, db);
            });
            for (int sectionIndex : sectionIndices) {
                int sectionBottom = bottomY + sectionIndex * 16;
                int localMinY = Math.max(0, this.area.minY() - sectionBottom);
                int localMaxY = Math.min(15, this.area.maxY() - sectionBottom);
                if (localMinY > localMaxY) {
                    continue;
                }
                built.add(new SectionTask(cx, cz, sectionIndex, sectionBottom,
                        localMinX, localMinY, localMinZ, localMaxX, localMaxY, localMaxZ));
                taskVolume += (long) (localMaxX - localMinX + 1)
                        * (localMaxY - localMinY + 1)
                        * (localMaxZ - localMinZ + 1);
            }
        }
        this.tasks = built;
        this.total = taskVolume;
        if (taskVolume == 0L) {
            this.done = true;
        }
    }

    /** 开始新一轮扫描（保留已有候选列表由调用方管理）。 */
    public void reset() {
        this.tasks = null;
        this.taskIndex = 0;
        this.cursorActive = false;
        this.skippedUnloaded = false;
        this.scanned = 0;
        this.total = Math.max(0L, this.area.volume());
        this.done = this.total == 0L;
    }

    /** 上一轮是否因区块未加载而跳过了任务（下一轮重试）。 */
    public boolean hasSkippedUnloaded() {
        return this.skippedUnloaded;
    }

    /** 取走并清空本次新发现的目标列表。 */
    public List<BlockPos> drainFound() {
        if (this.found.isEmpty()) {
            return List.of();
        }
        List<BlockPos> out = new ArrayList<>(this.found);
        this.found.clear();
        return out;
    }

    public boolean isDone() {
        return this.done;
    }

    /** 扫描进度 0..1。 */
    public double progress() {
        if (this.total <= 0L) {
            return 1.0D;
        }
        return Math.max(0.0D, Math.min(1.0D, this.scanned / (double) this.total));
    }

    public MineArea area() {
        return this.area;
    }

    public MineFilter filter() {
        return this.filter;
    }
}
