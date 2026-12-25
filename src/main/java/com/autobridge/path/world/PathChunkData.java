package com.autobridge.path.world;


/**
 * 单个区块的不可变寻路分类数据（16x16x世界高度），是缓存层的核心存储单元。
 *
 * <p>标志位语义与 {@link com.autobridge.path.model.PathWorldView} / {@code PathSnapshotWorldView} 完全一致：
 * 每格一个 {@code byte}，位定义见 {@link #FLAG_PASSABLE} 等。空气段（区块段为空或 null）不存数组，
 * 查询时直接返回 {@link #AIR_MASK}（空气 = 可穿过 + 完全可穿过 + 可替换）。
 *
 * <p>索引布局为 {@code (localY << 8) | (localZ << 4) | localX}（与原版 BlockState 容器索引一致），
 * 同一 Y 层内按 Z 再按 X 连续，便于 A* 邻居访问的局部性。
 *
 * <p><b>线程契约</b>：构造后所有字段 final、数组不再被任何代码改写；可安全交给后台搜索线程只读。
 * 未实现 {@code PathWorldView} 本身，而由 {@link CachedPathWorldView} 组合多个本对象并做区块查找。
 */
public final class PathChunkData {

    /** 脚/身体可占据该格（PathBlockRules.canWalkThrough）。 */
    public static final int FLAG_PASSABLE = 1;
    /** 可站在该格上方（PathBlockRules.canWalkOn）。 */
    public static final int FLAG_WALKABLE_ON = 1 << 1;
    /** 完全可穿过（PathBlockRules.canFullyPassThrough）。 */
    public static final int FLAG_FULLY_PASSABLE = 1 << 2;
    /** 可被放置的方块替换（空气/原版 replaceable）。 */
    public static final int FLAG_REPLACEABLE = 1 << 3;
    /** 可被挖掉（含相邻流体/上方坠落方块等位置相关安全检查）。 */
    public static final int FLAG_BREAKABLE = 1 << 4;
    /** 含水（FluidTags.WATER，含含水方块）。 */
    public static final int FLAG_WATER = 1 << 5;
    /** 可攀爬（梯子/藤蔓/脚手架等）。 */
    public static final int FLAG_CLIMBABLE = 1 << 6;
    /** 打包期内部位：状态本身满足可破坏前提，打包结束前会被清除，不对外暴露。 */
    public static final int FLAG_BREAK_CANDIDATE = 1 << 7;

    /** 空气格的标志位：可穿过 + 完全可穿过 + 可替换。 */
    public static final int AIR_MASK = FLAG_PASSABLE | FLAG_FULLY_PASSABLE | FLAG_REPLACEABLE;

    /** 打包期辅助位：该格含非空流体状态。 */
    static final byte AUX_FLUID = 1;
    /** 打包期辅助位：该格是坠落方块（FallingBlock）。 */
    static final byte AUX_FALLING = 1 << 1;

    /** {@code doorSections} 字节中 bit 2（原本空闲）：该格是灵魂沙。 */
    public static final int DOOR_FLAG_SOUL_SAND = 1 << 2;
    /** {@code doorSections} 字节中 bit 7（原本空闲）：该格是岩浆块。 */
    public static final int DOOR_FLAG_MAGMA_BLOCK = 1 << 7;
    /** 楼梯朝向打包段每段的字节数（4096 格 × 4 bit / 2）。 */
    public static final int STAIR_SECTION_BYTES = 2048;

    private final int chunkX;
    private final int chunkZ;
    private final int minY;
    private final int height;
    private final int sectionCount;

    /** 每个 16x16x16 段的逐格标志位；{@code null} 表示整段空气。 */
    private final byte[][] sections;
    private final byte[][] doorSections;
    /**
     * 每个 16x16x16 段的楼梯朝向编码（{@link com.autobridge.path.model.PathBlockRules#stairWalkUpCode}）：
     * 每格 4 bit（偶数下标在低 4 位，奇数下标在高 4 位），每段 2048 字节；{@code null} 表示该段没有可直走楼梯。
     */
    private final byte[][] stairSections;
    /**
     * 每列地表脚位 Y（索引 {@code (localZ << 4) | localX}），值为
     * {@link com.autobridge.path.model.PathWorldView#SURFACE_UNKNOWN} 表示未知/空列。
     */
    private final int[] surfaceFeetY;

    private final boolean allowOpenDoors;
    private final boolean breakabilityCaptured;
    private final long packedAtMillis;
    private final int nonEmptySections;
    private final long memoryBytes;

    /**
     * 旧构造函数（无楼梯朝向数据）：等价于传入 {@code stairSections = null}。
     *
     * @param sections 长度 = height/16 的数组；索引 = (y - minY) &gt;&gt; 4；每个元素要么为 4096 字节的标志位，要么为 {@code null}（整段空气）
     */
    public PathChunkData(int chunkX, int chunkZ, int minY, int height, byte[][] sections,
                         byte[][] doorSections,
                         boolean allowOpenDoors, boolean breakabilityCaptured, long packedAtMillis) {
        this(chunkX, chunkZ, minY, height, sections, doorSections, null, null,
                allowOpenDoors, breakabilityCaptured, packedAtMillis);
    }

    /**
     * @param sections      长度 = height/16 的数组；索引 = (y - minY) &gt;&gt; 4；每个元素要么为 4096 字节的标志位，要么为 {@code null}（整段空气）
     * @param doorSections  与 {@code sections} 等长；每个非 null 元素为 4096 字节（门轴/表面偏移/灵魂沙/岩浆块标志）
     * @param stairSections 与 {@code sections} 等长；每个非 null 元素为 2048 字节（每格 4 bit 楼梯朝向）；可为 {@code null}
     */
    public PathChunkData(int chunkX, int chunkZ, int minY, int height, byte[][] sections,
                         byte[][] doorSections, byte[][] stairSections,
                         boolean allowOpenDoors, boolean breakabilityCaptured, long packedAtMillis) {
        this(chunkX, chunkZ, minY, height, sections, doorSections, stairSections, null,
                allowOpenDoors, breakabilityCaptured, packedAtMillis);
    }

    /**
     * 带每列地表脚位的完整构造函数。
     *
     * @param surfaceFeetY 长度 256 的每列地表脚位数组（索引 {@code (localZ << 4) | localX}）；
     *                     为 {@code null} 时从标志位推导（旧缓存/旧测试构造）
     */
    public PathChunkData(int chunkX, int chunkZ, int minY, int height, byte[][] sections,
                         byte[][] doorSections, byte[][] stairSections, int[] surfaceFeetY,
                         boolean allowOpenDoors, boolean breakabilityCaptured, long packedAtMillis) {
        if (height < 0 || height % 16 != 0 || minY % 16 != 0) {
            throw new IllegalArgumentException("height/minY 必须是 16 的倍数: minY=" + minY + ", height=" + height);
        }
        int expectedSections = height >> 4;
        if (sections == null || sections.length != expectedSections) {
            throw new IllegalArgumentException("sections 长度应为 " + expectedSections
                    + "，实际 " + (sections == null ? "null" : sections.length));
        }
        if (doorSections != null && doorSections.length != expectedSections) {
            throw new IllegalArgumentException("doorSections 长度应为 " + expectedSections
                    + "，实际 " + doorSections.length);
        }
        if (stairSections != null && stairSections.length != expectedSections) {
            throw new IllegalArgumentException("stairSections 长度应为 " + expectedSections
                    + "，实际 " + stairSections.length);
        }
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.minY = minY;
        this.height = height;
        this.sectionCount = expectedSections;
        this.sections = sections;
        this.doorSections = doorSections;
        this.stairSections = stairSections;
        int[] surface = surfaceFeetY;
        if (surface != null && surface.length == 256) {
            surface = surface.clone();
        } else {
            surface = null;
        }
        this.allowOpenDoors = allowOpenDoors;
        this.breakabilityCaptured = breakabilityCaptured;
        this.packedAtMillis = packedAtMillis;

        int nonEmpty = 0;
        long bytes = 64L;
        for (int i = 0; i < expectedSections; i++) {
            byte[] section = sections[i];
            if (section != null) {
                if (section.length != 4096) {
                    throw new IllegalArgumentException("section 长度应为 4096，实际 " + section.length);
                }
                nonEmpty++;
                bytes += 4096L + 16L;
            }
            if (doorSections != null) {
                byte[] doors = doorSections[i];
                if (doors != null) {
                    if (doors.length != 4096) {
                        throw new IllegalArgumentException("door section 长度应为 4096，实际 " + doors.length);
                    }
                    bytes += 4096L + 16L;
                }
            }
            if (stairSections != null) {
                byte[] stairs = stairSections[i];
                if (stairs != null) {
                    if (stairs.length != STAIR_SECTION_BYTES) {
                        throw new IllegalArgumentException("stair section 长度应为 " + STAIR_SECTION_BYTES
                                + "，实际 " + stairs.length);
                    }
                    bytes += STAIR_SECTION_BYTES + 16L;
                }
            }
        }
        if (surface == null) {
            surface = deriveSurfaceFeetY(minY, height, sections, doorSections);
        }
        this.surfaceFeetY = surface;
        bytes += 256L * 4L + 16L;
        this.nonEmptySections = nonEmpty;
        this.memoryBytes = bytes;
    }

    /**
     * 旧数据/无地表数组时的兜底推导：仅依据每格可站立与水标志位从列顶向下扫描
     * （无法识别植被，旧缓存里树叶可能被当作支撑面）。
     */
    private static int[] deriveSurfaceFeetY(int minY, int height, byte[][] sections, byte[][] doorSections) {
        int[] out = new int[256];
        int topY = minY + height - 1;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int waterTop = com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN;
                int result = com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN;
                for (int y = topY; y >= minY; y--) {
                    int sy = (y - minY) >> 4;
                    byte[] section = sections[sy];
                    if (section == null) {
                        continue;
                    }
                    int index = ((y & 15) << 8) | (lz << 4) | lx;
                    int flags = section[index] & 0xFF;
                    if ((flags & FLAG_WALKABLE_ON) != 0) {
                        int feet = y + 1;
                        result = waterTop != com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN
                                && waterTop >= feet ? waterTop : feet;
                        break;
                    }
                    if ((flags & FLAG_WATER) != 0
                            && waterTop == com.autobridge.path.model.PathWorldView.SURFACE_UNKNOWN) {
                        waterTop = y;
                    }
                }
                out[(lz << 4) | lx] = result;
            }
        }
        return out;
    }

    /** 把区块坐标打包成缓存键（无碰撞，支持负坐标）。 */
    public static long chunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    public long key() {
        return chunkKey(this.chunkX, this.chunkZ);
    }

    public int chunkX() {
        return this.chunkX;
    }

    public int chunkZ() {
        return this.chunkZ;
    }

    public int minY() {
        return this.minY;
    }

    public int height() {
        return this.height;
    }

    public int sectionCount() {
        return this.sectionCount;
    }

    public boolean allowOpenDoors() {
        return this.allowOpenDoors;
    }

    public boolean breakabilityCaptured() {
        return this.breakabilityCaptured;
    }

    public long packedAtMillis() {
        return this.packedAtMillis;
    }

    /** 非空区块段数量（用于调试/统计；数值越大该区块占内存越多）。 */
    public int nonEmptySections() {
        return this.nonEmptySections;
    }

    /** 该区块占用的内存估算（字节）。 */
    public long memoryBytes() {
        return this.memoryBytes;
    }

    /** 存储层使用：直接访问第 {@code sectionIndex} 段的原始字节数组（可能为 {@code null}）。 */
    byte[] rawSection(int sectionIndex) {
        return this.sections[sectionIndex];
    }

    byte[] rawDoorSection(int sectionIndex) {
        return this.doorSections == null ? null : this.doorSections[sectionIndex];
    }

    byte[] rawStairSection(int sectionIndex) {
        return this.stairSections == null ? null : this.stairSections[sectionIndex];
    }

    /**
     * 取格子标志位（局部坐标 localX/localZ ∈ [0,15]，y 为世界坐标）；越界/世界高度外返回 0（全部谓词 false）。
     */
    public int flagsLocal(int localX, int y, int localZ) {
        if (y < this.minY || y >= this.minY + this.height) {
            return 0;
        }
        int sectionIndex = (y - this.minY) >> 4;
        byte[] section = this.sections[sectionIndex];
        if (section == null) {
            return AIR_MASK;
        }
        int index = ((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
        return section[index] & 0xFF;
    }

    public int doorAxisLocal(int localX, int y, int localZ) {
        if (this.doorSections == null || y < this.minY || y >= this.minY + this.height) {
            return 0;
        }
        int sectionIndex = (y - this.minY) >> 4;
        byte[] doors = this.doorSections[sectionIndex];
        if (doors == null) {
            return 0;
        }
        int index = ((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
        return doors[index] & 3;
    }

    public int surfaceOffset16Local(int localX, int y, int localZ) {
        if (this.doorSections == null || y < this.minY || y >= this.minY + this.height) {
            return 0;
        }
        int sectionIndex = (y - this.minY) >> 4;
        byte[] doors = this.doorSections[sectionIndex];
        if (doors == null) {
            return 0;
        }
        int index = ((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
        return (doors[index] >>> 3) & 0xF;
    }

    /** 该格是否是灵魂沙（不存在/越界/世界高度外返回 {@code false}）。 */
    public boolean isSoulSandLocal(int localX, int y, int localZ) {
        if (this.doorSections == null || y < this.minY || y >= this.minY + this.height) {
            return false;
        }
        int sectionIndex = (y - this.minY) >> 4;
        byte[] doors = this.doorSections[sectionIndex];
        if (doors == null) {
            return false;
        }
        int index = ((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
        return (doors[index] & DOOR_FLAG_SOUL_SAND) != 0;
    }

    /** 该方块是否是岩浆块（不存在/越界/世界高度外返回 {@code false}）。 */
    public boolean isMagmaBlockLocal(int localX, int y, int localZ) {
        if (this.doorSections == null || y < this.minY || y >= this.minY + this.height) {
            return false;
        }
        int sectionIndex = (y - this.minY) >> 4;
        byte[] doors = this.doorSections[sectionIndex];
        if (doors == null) {
            return false;
        }
        int index = ((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
        return (doors[index] & DOOR_FLAG_MAGMA_BLOCK) != 0;
    }

    /** 该格的“可直走楼梯”朝向编码（0 = 不是；1..4 = 四个方向）；越界/无数据返回 0。 */
    public int stairWalkUpCodeLocal(int localX, int y, int localZ) {
        if (this.stairSections == null || y < this.minY || y >= this.minY + this.height) {
            return 0;
        }
        int sectionIndex = (y - this.minY) >> 4;
        byte[] stairs = this.stairSections[sectionIndex];
        if (stairs == null) {
            return 0;
        }
        int index = ((y & 15) << 8) | ((localZ & 15) << 4) | (localX & 15);
        int packed = stairs[index >>> 1] & 0xFF;
        return (index & 1) == 0 ? (packed & 0xF) : ((packed >>> 4) & 0xF);
    }

    /** 该格是否为可从 {@code (stepX, stepZ)} 方向直接走上去的底部直楼梯。 */
    public boolean isStairWalkUpLocal(int localX, int y, int localZ, int stepX, int stepZ) {
        return com.autobridge.path.model.PathBlockRules.stairWalkUpCodeMatches(
                stairWalkUpCodeLocal(localX, y, localZ), stepX, stepZ);
    }

    /** 该列（局部坐标 0..15）的地表脚位 Y；无数据/空列返回 {@code PathWorldView.SURFACE_UNKNOWN}。 */
    public int surfaceFeetYLocal(int localX, int localZ) {
        return this.surfaceFeetY[((localZ & 15) << 4) | (localX & 15)];
    }

    /** 存储层使用：直接访问 256 列地表脚位数组（只读，勿修改）。 */
    int[] rawSurfaceFeetY() {
        return this.surfaceFeetY;
    }

    public boolean isPassableLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_PASSABLE) != 0;
    }

    public boolean isWalkableOnLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_WALKABLE_ON) != 0;
    }

    public boolean isFullyPassableLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_FULLY_PASSABLE) != 0;
    }

    public boolean isReplaceableLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_REPLACEABLE) != 0;
    }

    public boolean isBreakableLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_BREAKABLE) != 0;
    }

    public boolean isWaterLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_WATER) != 0;
    }

    public boolean isClimbableLocal(int localX, int y, int localZ) {
        return (flagsLocal(localX, y, localZ) & FLAG_CLIMBABLE) != 0;
    }

    /** 水面格：本身是水且上方不是水。 */
    public boolean isWaterSurfaceLocal(int localX, int y, int localZ) {
        return isWaterLocal(localX, y, localZ) && !isWaterLocal(localX, y + 1, localZ);
    }

    @Override
    public String toString() {
        return "PathChunkData{chunk=(" + this.chunkX + "," + this.chunkZ + ")"
                + ", minY=" + this.minY + ", height=" + this.height
                + ", sections=" + this.nonEmptySections + "/" + this.sectionCount
                + ", allowOpenDoors=" + this.allowOpenDoors
                + ", breakability=" + this.breakabilityCaptured
                + ", packedAt=" + this.packedAtMillis
                + ", bytes=" + this.memoryBytes + "}";
    }
}
