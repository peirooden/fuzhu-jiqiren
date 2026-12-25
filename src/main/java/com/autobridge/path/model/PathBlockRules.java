package com.autobridge.path.model;

import net.minecraft.block.AbstractFireBlock;
import net.minecraft.block.AbstractSkullBlock;
import net.minecraft.block.AmethystClusterBlock;
import net.minecraft.block.AzaleaBlock;
import net.minecraft.block.BambooBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.CactusBlock;
import net.minecraft.block.CarpetBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.FenceBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.InfestedBlock;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.FluidBlock;
import net.minecraft.block.PistonExtensionBlock;
import net.minecraft.block.PaneBlock;
import net.minecraft.block.PlantBlock;
import net.minecraft.block.PointedDripstoneBlock;
import net.minecraft.block.ScaffoldingBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.SnowBlock;
import net.minecraft.block.StainedGlassBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.block.VineBlock;
import net.minecraft.block.WallBlock;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.block.enums.DoorHinge;
import net.minecraft.block.enums.SlabType;
import net.minecraft.block.enums.StairShape;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.fluid.FlowableFluid;
import net.minecraft.fluid.FluidState;
import net.minecraft.item.AliasedBlockItem;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.TallBlockItem;
import net.minecraft.item.VerticallyAttachableBlockItem;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.EmptyBlockView;
import net.minecraft.world.World;
import net.minecraft.world.border.WorldBorder;

/**
 * 方块分类与世界视图谓词的统一规则表（近似 Baritone 的障碍处理）。
 *
 * <p>所有方法都是无状态的纯静态查询，只在主线程调用（不做任何缓存）。
 * {@link PathWorldView} 的各种判定（{@link com.autobridge.path.view.ClientPathWorldView}）都委托到这里，
 * 便于集中维护且避免在视图实现里重复写死方块列表。
 *
 * <p><b>与 Baritone 的关系（思路来源说明）：</b>本类的分类划分参考了 Baritone（b1214）
 * {@code MovementHelper} 的做法——{@code canWalkThrough} / {@code canWalkThroughPosition} /
 * {@code canWalkOn} / {@code canWalkOnPosition} / {@code avoidWalkingInto} /
 * {@code fullyPassableBlockState} / {@code isFlowing} / {@code isWaterloggedSolidTop} /
 * {@code isReplaceable} / {@code canPlaceAgainst} / {@code isBlockNormalCube} /
 * {@code avoidBreaking} 这些判定维度的划分方式（空气、水与含水方块、门/栅栏门/活板门、
 * 低矮可踩方块、可攀爬方块、危险与“不可进入”方块、坠落方块、液体邻格等），
 * 但这里的代码是按本模组自己的执行层（游泳 / 开门 / 攀爬 / 逐格瞬挖）重写的独立实现，
 * 不是 Baritone 源码的复制。Baritone 中依赖其设置项（{@code allowVines}、
 * {@code assumeWalkOnWater}、{@code allowWalkOnLava}、{@code allowWalkOnBottomSlab}、
 * {@code blocksToAvoid}、{@code blocksToDisallowBreaking} 等）的分支，在本模组统一取“最保守”的取值，
 * 且保留本模组额外的安全规则（见各方法说明）。岩浆块可站立由带 {@code allowWalkOnMagmaBlocks}
 * 参数的显式重载提供，默认语义仍然把岩浆块当作危险方块。
 *
 * <p>语义约定：
 * <ul>
 *   <li>本类大多数方法不检查区块是否加载/y 是否越界，这些由调用方（世界视图）负责；
 *       但 {@link #canBreak}、{@link #hasAdjacentFluid}、{@link #hasFallingBlockAbove}、
 *       {@link #canPlaceAgainst}、{@link #isFlowing} 会自行用 {@code isInBuildLimit} 兜底；</li>
 *   <li>“可通过”（canWalkThrough）指脚/身体能占据该格；</li>
 *   <li>“可完全通过”（canFullyPassThrough）更严格，用于跳跃/跑酷的净空判定；</li>
 *   <li>“可站立”（canWalkOn）指该格顶面能作为支撑面；</li>
 *   <li>“可破坏”（canBreak）指实心、非液体、非危险、硬度 >= 0 且不含“破坏即危险”情形的方块
 *       （本身/正上方为坠落方块，或相邻格含流体，见 {@link #canBreak(World, BlockPos)}）。</li>
 * </ul>
 */
public final class PathBlockRules {

    /** 支撑面“完整脚印”的最小水平尺寸（X/Z 方向碰撞盒宽度），略小于 1 以容忍浮点误差。 */
    private static final double FULL_FACE_MIN = 0.99D;

    /** 满方块顶面高度的最小 Y 值（>= 0.99 视为满高方块/楼梯/上半台阶等）。 */
    private static final double FULL_BLOCK_MIN_Y = 0.99D;

    /** 挖掘 tick 上限：避免基岩外的高硬度方块（黑曜石等）给出天文数字代价。 */
    private static final double MAX_BREAK_TICKS = 2000.0D;

    /** 流体的“满格/源头”液面值（等价 Baritone 中的“液面 != 8 视为流动”判断）。 */
    private static final int FLUID_FULL_LEVEL = 8;

    /** 雪层可通过的最大层数（Baritone 取“< 3”，因为 3 层及以上会顶到 2 格高的天花板）。 */
    private static final int SNOW_LAYERS_MAX_PASSABLE = 2;

    private PathBlockRules() {
    }

    // ------------------------------------------------------------------
    // 水 / 液体
    // ------------------------------------------------------------------

    /**
     * 方块是否含水（流体状态属于 {@link FluidTags#WATER}，包括流水格与含水方块）。
     *
     * <p>与 Baritone 的 {@code MovementHelper.isWater} 同义：只看流体状态而不看方块类型，
     * 因此含水方块（waterlogged，如含水楼梯/台阶/墙）也会返回 {@code true}。
     */
    public static boolean isWater(BlockState state) {
        return state.getFluidState().isIn(FluidTags.WATER);
    }

    /**
     * {@link #isWater(BlockState)} 的坐标便捷重载。
     */
    public static boolean isWater(World world, BlockPos pos) {
        return isWater(world.getBlockState(pos));
    }

    /**
     * 方块是否含岩浆（岩浆源或流动岩浆；对应 Baritone 的 {@code MovementHelper.isLava}）。
     */
    public static boolean isLava(BlockState state) {
        return state.getFluidState().isIn(FluidTags.LAVA);
    }

    /**
     * 该格方块是否是灵魂沙（行走速度 ×0.4 的减速方块）。
     */
    public static boolean isSoulSand(BlockState state) {
        return state.isOf(Blocks.SOUL_SAND);
    }

    /**
     * {@link #isSoulSand(BlockState)} 的坐标便捷重载。
     */
    public static boolean isSoulSand(World world, BlockPos pos) {
        return isSoulSand(world.getBlockState(pos));
    }

    /**
     * 该格方块是否是岩浆块（默认被 {@link #isHazardous(BlockState)} 视为危险、不可站立；
     * 结构视图只回报该位，是否允许踩岩浆块由搜索/执行层根据冻结选项决定）。
     */
    public static boolean isMagmaBlock(BlockState state) {
        return state.isOf(Blocks.MAGMA_BLOCK);
    }

    /**
     * {@link #isMagmaBlock(BlockState)} 的坐标便捷重载。
     */
    public static boolean isMagmaBlock(World world, BlockPos pos) {
        return isMagmaBlock(world.getBlockState(pos));
    }

    // ------------------------------------------------------------------
    // 可直接走上（无需跳跃）的楼梯
    // ------------------------------------------------------------------

    /** {@link #stairWalkUpCode(BlockState)}：不是可直走楼梯。 */
    public static final int STAIR_WALK_UP_NONE = 0;
    /** 可直走楼梯，朝 +X（东）。 */
    public static final int STAIR_WALK_UP_POS_X = 1;
    /** 可直走楼梯，朝 -X（西）。 */
    public static final int STAIR_WALK_UP_NEG_X = 2;
    /** 可直走楼梯，朝 +Z（南）。 */
    public static final int STAIR_WALK_UP_POS_Z = 3;
    /** 可直走楼梯，朝 -Z（北）。 */
    public static final int STAIR_WALK_UP_NEG_Z = 4;

    /**
     * 该方块状态是否为“可以直接走上去”的楼梯，并返回其朝向编码（0 = 不是，1..4 = 四个水平方向）。
     *
     * <p>判定与 Baritone 的 {@code StairSteps.walkUp} 完全一致：底部半格（{@code HALF == BOTTOM}）、
     * 直楼梯（{@code SHAPE == STRAIGHT}），且 {@code FACING} 为水平方向。朝向编码对应玩家
     * 走上楼梯时的水平移动方向（即楼梯的 {@code FACING}）：1 = +X、2 = -X、3 = +Z、4 = -Z。
     */
    public static int stairWalkUpCode(BlockState state) {
        if (state == null) {
            return STAIR_WALK_UP_NONE;
        }
        if (!(state.getBlock() instanceof StairsBlock)) {
            return STAIR_WALK_UP_NONE;
        }
        if (state.get(StairsBlock.HALF) != BlockHalf.BOTTOM) {
            return STAIR_WALK_UP_NONE;
        }
        if (state.get(StairsBlock.SHAPE) != StairShape.STRAIGHT) {
            return STAIR_WALK_UP_NONE;
        }
        Direction facing = state.get(StairsBlock.FACING);
        if (facing == null || !facing.getAxis().isHorizontal()) {
            return STAIR_WALK_UP_NONE;
        }
        int dx = facing.getOffsetX();
        int dz = facing.getOffsetZ();
        if (dx == 1 && dz == 0) {
            return STAIR_WALK_UP_POS_X;
        }
        if (dx == -1 && dz == 0) {
            return STAIR_WALK_UP_NEG_X;
        }
        if (dx == 0 && dz == 1) {
            return STAIR_WALK_UP_POS_Z;
        }
        if (dx == 0 && dz == -1) {
            return STAIR_WALK_UP_NEG_Z;
        }
        return STAIR_WALK_UP_NONE;
    }

    /**
     * 朝向编码 {@code code} 是否与水平步进 {@code (stepX, stepZ)} 匹配。
     * 非基数单步（{@code (0,0)}、斜向或绝对值大于 1）一律返回 {@code false}。
     */
    public static boolean stairWalkUpCodeMatches(int code, int stepX, int stepZ) {
        switch (code) {
            case STAIR_WALK_UP_POS_X:
                return stepX == 1 && stepZ == 0;
            case STAIR_WALK_UP_NEG_X:
                return stepX == -1 && stepZ == 0;
            case STAIR_WALK_UP_POS_Z:
                return stepX == 0 && stepZ == 1;
            case STAIR_WALK_UP_NEG_Z:
                return stepX == 0 && stepZ == -1;
            default:
                return false;
        }
    }

    /**
     * 方块状态是否为可从 {@code (stepX, stepZ)} 方向直接走上去的底部直楼梯。
     */
    public static boolean isStairWalkUp(BlockState state, int stepX, int stepZ) {
        return stairWalkUpCodeMatches(stairWalkUpCode(state), stepX, stepZ);
    }

    /**
     * 方块状态是否携带“非空流体”（对应 Baritone 的 {@code MovementHelper.isLiquid}：
     * 纯液体方块与含水方块都为 {@code true}）。
     *
     * <p>注意：与 {@link #isWater(BlockState)} 不同，这里不区分水/岩浆，
     * 用来判断“这一格是不是流体/是否会被流动影响”时更直观。
     */
    public static boolean isLiquid(BlockState state) {
        return !state.getFluidState().isEmpty();
    }

    /**
     * {@link #isLiquid(BlockState)} 的坐标便捷重载。
     */
    public static boolean isLiquid(World world, BlockPos pos) {
        return isLiquid(world.getBlockState(pos));
    }

    /**
     * 该格流体是否“正在流动”（对应 Baritone 的 {@code MovementHelper.isFlowing} 思路）：
     *
     * <ol>
     *   <li>不是 {@link FlowableFluid}（不含流体，或不是水/岩浆类可流动流体）→ {@code false}；</li>
     *   <li>液面 {@code getLevel() != 8}（非满格，也就是已经在下流或横流）→ {@code true}；</li>
     *   <li>液面满格时仍检查四个水平邻格：只要有一格是“可能流动”（同类可流动流体且液面不满），
     *       就认为本格也会跟着流动 → {@code true}（Baritone 对“源头方块会横向流开”的处理）。</li>
     * </ol>
     *
     * <p>越界安全：相邻格若超出世界高度/边界，用 {@link World#isInBuildLimit(BlockPos)} 跳过，
     * 不读取越界坐标。
     *
     * <p>当前主要用于诊断与后续可能的“流动水代价加权”；{@link #canWalkThrough} 仍允许游过流动水
     * （本模组执行层是游泳，而不是 Baritone 的“把水面当成可站立面跳着走”）。
     */
    public static boolean isFlowing(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        FluidState fluid = state.getFluidState();
        if (!(fluid.getFluid() instanceof FlowableFluid)) {
            return false;
        }
        if (fluid.getLevel() != FLUID_FULL_LEVEL) {
            return true; // 液面不满：这一格本身就在流动
        }
        for (Direction direction : Direction.values()) {
            if (!direction.getAxis().isHorizontal()) {
                continue;
            }
            BlockPos neighbor = pos.offset(direction);
            if (!world.isInBuildLimit(neighbor)) {
                continue; // 越界邻格：不读取越界坐标
            }
            if (possiblyFlowing(world.getBlockState(neighbor))) {
                return true; // 邻格是液面不满的同类流体 → 源头会横向流开，视为流动
            }
        }
        return false;
    }

    /**
     * 门/栅栏门的朝向轴编码：{@code 0} = 不是门/栅栏门，{@code 1} = X 轴（朝东/西），
     * {@code 2} = Z 轴（朝南/北）。用于判断穿越门时的通行方向。
     */
    public static int doorAxis(BlockState state) {
        if (state == null) {
            return 0;
        }
        Block block = state.getBlock();
        if (!(block instanceof DoorBlock) && !(block instanceof FenceGateBlock)) {
            return 0;
        }
        if (!state.contains(Properties.HORIZONTAL_FACING)) {
            return 0;
        }
        Direction facing = state.get(Properties.HORIZONTAL_FACING);
        return facing.getAxis() == Direction.Axis.X ? 1 : 2;
    }

    /**
     * {@link #doorAxis(BlockState)} 的坐标便捷重载。
     */
    public static int doorAxis(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return 0;
        }
        return doorAxis(world.getBlockState(pos));
    }

    public static boolean canStepAcrossDoor(World world, BlockPos from, BlockPos to) {
        if (world == null || from == null || to == null) {
            return true;
        }
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        if (dx == 0 && dz == 0) {
            return true;
        }
        int fromAxis = doorAxis(world, from);
        int toAxis = doorAxis(world, to);
        if (fromAxis == 0 && toAxis == 0) {
            return true;
        }
        if (dx != 0 && dz != 0) {
            return false;
        }
        int moveAxis = dx != 0 ? 1 : 2;
        return (fromAxis == 0 || fromAxis == moveAxis) && (toAxis == 0 || toAxis == moveAxis);
    }

    /**
     * 该格是否“可能是流动流体”：流体类型是 {@link FlowableFluid} 且液面不是满格。
     *
     * <p>对应 Baritone 的 {@code possiblyFlowing}（用于源头方块的横向流动判定）。
     */
    private static boolean possiblyFlowing(BlockState state) {
        FluidState fluid = state.getFluidState();
        return fluid.getFluid() instanceof FlowableFluid && fluid.getLevel() != FLUID_FULL_LEVEL;
    }

    /**
     * 是否为“含水且顶面仍是完整实心面”的方块（对应 Baritone 的
     * {@code MovementHelper.isWaterloggedSolidTop}）。
     *
     * <p>典型例子：含水的上半台阶、含水的实心方块（如含水铜格栅）。这类方块里的水被压在脚下，
     * 顶面就是正常的地板，既不该当成“可游过去的水”，也不该当成“不能站的水”，因此：
     * <ul>
     *   <li>{@link #canWalkOn} 允许它作为支撑面；</li>
     *   <li>{@link #canWalkThrough} 仍按实心处理（碰撞非空即不可穿过），即“含水实体方块仍是实心”。</li>
     * </ul>
     *
     * <p>实现与 Baritone 相同：检查 {@code WATERLOGGED} 属性为真，再用空世界视图 + 原点判断朝上的面
     * 是否为“完整实心正方形”（{@code isSideSolidFullSquare}，等价 Mojang 的 {@code isFaceSturdy}），
     * 避免为了一个属性查询去读世界。
     */
    public static boolean isWaterloggedSolidTop(BlockState state) {
        return state.contains(Properties.WATERLOGGED)
                && state.get(Properties.WATERLOGGED)
                && state.isSideSolidFullSquare(EmptyBlockView.INSTANCE, BlockPos.ORIGIN, Direction.UP);
    }

    // ------------------------------------------------------------------
    // 可通过（feet/body 可占据该格）
    // ------------------------------------------------------------------

    /**
     * 玩家脚/身体能否占据该格（近似 Baritone 的 canWalkThrough）。
     *
     * <p>判定顺序（对应 Baritone {@code canWalkThroughBlockState} + {@code canWalkThroughPosition}
     * 的分层思路，但按本模组执行层改写）：
     *
     * <ul>
     *   <li>空气：可通过；</li>
     *   <li>水（碰撞为空）：可通过（执行层将游泳/涉水，代价更高）；气泡柱、含水实体方块（碰撞非空）
     *       仍不可穿过——即“含水方块按实心处理”。Baritone 对“流动水/水面”还有额外限制
     *       （流动水不可走、水面要看上方是否也是水），本模组用游泳执行层，故保留可通过；
     *       需要更严格判定时可自行调用 {@link #isFlowing(World, BlockPos)}；</li>
     *   <li>“不可进入”的方块（{@link #avoidWalkingInto(BlockState)}）：危险方块（火、蜘蛛网、
     *       仙人掌、甜浆果丛、岩浆块、细雪、蜂蜜块、营火、滴水石锥、垂滴叶、凋零玫瑰、末地传送门、
     *       气泡柱等）、岩浆及其它非水液体、可可果、头颅、潜影盒、末地烛、紫水晶簇、杜鹃花丛等，
     *       一律不可通过；</li>
     *   <li>{@code allowOpenDoors} 为真时：木门（{@link BlockTags#WOODEN_DOORS}，不含铁门/铜门）
     *       与栅栏门视为可通过（执行层负责开门）；关闭的铁门/铜门等按碰撞判定为不可通过，
     *       已经打开的木门/栅栏门因为碰撞为空，即使 {@code allowOpenDoors} 为假也是可通过的；</li>
     *   <li>活板门：一律不可通过（Baritone canWalkThrough = NO）；</li>
     *   <li>可攀爬方块（{@link #isClimbable(BlockState)}：梯子、藤蔓、脚手架、洞穴藤蔓等）：
     *       按可通过处理（执行层负责攀爬）；</li>
     *   <li>低矮可踩方块（{@link #isLowPassableBlock}：底部台阶、地毯、层数 &lt;= 2 的雪层）：
     *       视为可通过（玩家可直接迈过去）；上半台阶、双层台阶、层数 &gt;= 3 的雪层不可通过
     *       （Baritone 同样取“雪层 &lt; 3”而不是原版的 &lt; 5，因为 3 层以上会顶到 2 格高的天花板）；</li>
     *   <li>其余按碰撞盒判定：草、花、铁轨、红石线、火把、绊线等无碰撞方块可通过；
     *       实心方块 / 栅栏 / 墙 / 玻璃板 / 箱子等碰撞非空的方块不可通过。</li>
     * </ul>
     *
     * <p>与本类旧版本的差别：把 Baritone 的“明确 NO 清单”（可可果、头颅、潜影盒、末地烛、
     * 紫水晶簇、杜鹃花丛）合并进 {@link #avoidWalkingInto(BlockState)} 统一入口，
     * 并把雪层上限写成显式常量；对既有用例（底部台阶/地毯/雪层可通过、门与栅栏门可通过、
     * 活板门不可通过、栅栏与墙不可通过、水可通过）判定结果保持不变。
     */
    public static boolean canWalkThrough(World world, BlockPos pos, boolean allowOpenDoors) {
        BlockState state = world.getBlockState(pos);
        if (state.isAir()) {
            return true;
        }
        // 1) 水：碰撞为空才可游过；含水实体方块（碰撞非空）仍按实心处理，气泡柱不可走。
        //    注意顺序：avoidWalkingInto 会把“任何流体”都算作不可进入，所以必须先处理水。
        if (isWater(state)) {
            if (state.isOf(Blocks.BUBBLE_COLUMN)) {
                return false;
            }
            return state.getCollisionShape(world, pos).isEmpty();
        }
        // 2) “不可进入”方块：危险方块、其它非水液体（岩浆/流动岩浆）、可可果/头颅/潜影盒/
        //    末地烛/紫水晶簇/杜鹃等（Baritone 的 NO 清单 + 我们自己的危险清单）。
        if (avoidWalkingInto(state)) {
            return false;
        }
        // 3) 允许开门时：木门 / 栅栏门视为可通过（执行层负责打开）。
        if (allowOpenDoors && isOpenableDoor(state)) {
            return true;
        }
        // 4) 活板门一律不可穿过（Baritone canWalkThrough = NO，即使打开也不当作可通行格）。
        if (state.getBlock() instanceof TrapdoorBlock) {
            return false;
        }
        // 5) 可攀爬方块（梯子、藤蔓、脚手架等）按可通过处理（执行层负责攀爬）。
        if (isClimbable(state)) {
            return true;
        }
        // 6) 低矮可踩方块（底部台阶、地毯、<=2 层雪）作为可通过格。
        if (isLowPassableBlock(state)) {
            return true;
        }
        // 7) 雪层：走到这里说明层数 >= 3（<= 2 已在上面返回），会挡住 2 格高的通道，不通过。
        if (state.getBlock() instanceof SnowBlock) {
            return false;
        }
        // 8) 其余：无碰撞即可通过（草/花/铁轨/绊线/火把等；火把有碰撞小盒，按实际判定）。
        return state.getCollisionShape(world, pos).isEmpty();
    }

    /**
     * 该格是否“完全可穿过”（近似 Baritone 的 fullyPassable，用于跳跃/跑酷净空判定）。
     *
     * <p>比 {@link #canWalkThrough} 严格得多：只接受空气或纯粹的无碰撞、无液体、非危险的空白空间；
     * 排除门/栅栏门/活板门/台阶/地毯/雪层/植物类/藤蔓/梯子/脚手架/绊线/蜘蛛网/火/液体/危险方块，
     * 以及 {@link #avoidWalkingInto(BlockState)} 认定的危险与装饰方块（可可果、头颅、潜影盒、
     * 末地烛、紫水晶簇、杜鹃、末地传送门等，对应 Baritone {@code fullyPassableBlockState} 的排除项）。
     *
     * <p>Baritone 在这里的最后一步用 {@code isPathfindable(LAND)} 兜底，我们改用更严格的
     * “碰撞盒必须为空”：因为本方法服务于跳跃净空，宁可少算一格可跳空间，也不要让玩家卡在半空。
     * （要求“必须是空气”也能满足语义，这里对无碰撞的空白方块略宽松。）
     */
    public static boolean canFullyPassThrough(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        if (state.isAir()) {
            return true;
        }
        // 流体（水/岩浆/含水方块）、危险方块、Baritone 明确排除的装饰/容器方块。
        if (avoidWalkingInto(state)) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof DoorBlock
                || block instanceof FenceGateBlock
                || block instanceof TrapdoorBlock
                || block instanceof VineBlock
                || block instanceof LadderBlock
                || block instanceof ScaffoldingBlock
                || isClimbable(state)
                || block instanceof PlantBlock
                || block instanceof SnowBlock
                || isLowPassableBlock(state)
                || state.isOf(Blocks.TRIPWIRE)
                || state.isOf(Blocks.COBWEB)) {
            return false;
        }
        return state.getCollisionShape(world, pos).isEmpty();
    }

    /**
     * 方块是否可攀爬（梯子、藤蔓、脚手架、洞穴藤蔓、缠怨藤/缠魂藤等可攀爬方块）。
     *
     * <p>比 Baritone 的 {@code isClimbable}（只认梯子、藤蔓、缠魂藤、缠怨藤及其植株）
     * 多了脚手架与 {@link BlockTags#CLIMBABLE} 里的洞穴藤蔓等，因为本模组执行层会主动爬它们。
     */
    public static boolean isClimbable(BlockState state) {
        Block block = state.getBlock();
        return block instanceof LadderBlock
                || block instanceof VineBlock
                || block instanceof ScaffoldingBlock
                || state.isIn(BlockTags.CLIMBABLE);
    }

    /**
     * {@link #isClimbable(BlockState)} 的坐标便捷重载。
     */
    public static boolean isClimbable(World world, BlockPos pos) {
        return isClimbable(world.getBlockState(pos));
    }

    // ------------------------------------------------------------------
    // 不可进入（避免走进去）
    // ------------------------------------------------------------------

    /**
     * 是否应该“避免走进这一格”（对应 Baritone 的 {@code MovementHelper.avoidWalkingInto}，
     * 并按本模组的危险清单扩充）。
     *
     * <p>Baritone 的原语义：任何含非空流体状态的方块（水/岩浆/流水/含水方块）、岩浆块、
     * 仙人掌、甜浆果丛、火/灵魂火、末地传送门、蜘蛛网、气泡柱都会造成伤害、减速或卡住，
     * 走进去是亏的。本模组在此之上再加自己的危险项（{@link #isHazardous(BlockState)}：
     * 细雪、蜂蜜块、营火、滴水石锥、垂滴叶、凋零玫瑰、岩浆炼药锅等），以及 Baritone
     * {@code canWalkThroughBlockState} 里标 NO 的装饰/容器方块（可可果、头颅、潜影盒、
     * 末地烛、紫水晶簇、杜鹃花丛）。
     *
     * <p>调用注意：水（含含水方块）也会让本方法返回 {@code true}。{@link #canWalkThrough} 在
     * 调用它之前已经先处理了“水可游过”的分支，所以不要调换两者的顺序。
     *
     * <p>本重载是结构判定：岩浆块属于危险方块，始终返回 {@code true}（不可进入）。
     * 需要按冻结选项允许踩岩浆块时使用 {@link #avoidWalkingInto(BlockState, boolean)}。
     */
    public static boolean avoidWalkingInto(BlockState state) {
        return avoidWalkingInto(state, false);
    }

    /**
     * {@link #avoidWalkingInto(BlockState)} 的可选岩浆块重载。
     *
     * @param allowWalkOnMagmaBlocks 为 {@code true} 时岩浆块不再按危险方块拒绝（其余危险/装饰/液体判定不变）
     */
    public static boolean avoidWalkingInto(BlockState state, boolean allowWalkOnMagmaBlocks) {
        if (isHazardous(state)
                && !(allowWalkOnMagmaBlocks && state.isOf(Blocks.MAGMA_BLOCK))) {
            // 火/岩浆/仙人掌/甜浆果/蜘蛛网/气泡柱/细雪/蜂蜜/营火/滴水石锥/垂滴叶/凋零玫瑰/末地传送门等
            return true;
        }
        if (isLiquid(state)) {
            return true; // 任何流体（水、岩浆、流水）与含水方块
        }
        Block block = state.getBlock();
        return block instanceof AbstractSkullBlock
                || block instanceof ShulkerBoxBlock
                || block instanceof AmethystClusterBlock
                || block instanceof AzaleaBlock
                || state.isOf(Blocks.COCOA)
                || state.isOf(Blocks.END_ROD);
    }

    // ------------------------------------------------------------------
    // 可站立（支撑面）
    // ------------------------------------------------------------------

    /**
     * 能否站在该格方块的上方（近似 Baritone 的 canWalkOn）。
     *
     * <p>判定顺序：
     * <ul>
     *   <li>空气、危险方块（{@link #isHazardous}）：不可站立（Baritone 同样排除岩浆块/气泡柱/蜂蜜块）；</li>
     *   <li>纯液体方块（水/岩浆的源与流体格，被 {@link #isHazardous} 一并拦下）：不可站立。
     *       Baritone 允许在“水面”或（打开设置时）岩浆面上走，本模组执行层是游泳/上浮，
     *       故统一按不可站立处理（保守取值）；</li>
     *   <li>含水方块：只有 {@link #isWaterloggedSolidTop(BlockState)}（顶面仍是完整实心面，
     *       如含水上半台阶）才可站立；含水底部台阶等其余含水方块不可站立；</li>
     *   <li>活板门、门、栅栏门、梯子、藤蔓、脚手架及所有可攀爬方块：不可站立。
     *       （Baritone 对梯子本身返回 YES；本模组的攀爬逻辑不需要把梯子当支撑面，保持既有拒绝语义。）</li>
     *   <li>Baritone {@code canWalkOnBlockState} 的 YES 清单（见 {@link #isBaritoneWalkOnYes}）：
     *       杜鹃花丛、耕地、土径、灵魂沙，箱子/陷阱箱/末影箱，玻璃与染色玻璃——这些方块的碰撞盒
     *       并不是满方块（耕地 15/16、灵魂沙 14/16、箱子宽 0.875），单靠 footprint 检查会被漏掉；</li>
     *   <li>其余按碰撞盒判定：
     *       <ul>
     *         <li>碰撞盒必须基本铺满整格（X/Z 宽度 &gt;= 0.99），否则不可站立：栅栏、墙、玻璃板、
     *             灯笼、火把、告示牌、铁轨等被剔除；</li>
     *         <li>碰撞盒顶面高度 &gt;= 0.99 的方块（满方块、楼梯、上半台阶、双层台阶等）可站立；</li>
     *         <li>低矮可站立方块（{@link #isLowWalkableSupport}：底部台阶、地毯、任意层数的雪层）
     *             虽有体积但可踩在上面，视为可站立（层数 1 的雪碰撞为空，已在前面被拒绝）。</li>
     *       </ul>
     *   </li>
     * </ul>
     *
     * <p>与 Baritone 的另一处差异：Baritone 用 {@code isBlockNormalCube}（碰撞形状是否满方块）
     * 直接判定满方块；本模组用“宽度 + 顶面高度”检查，能同时接受楼梯/上半台阶这类
     * 非满方块但可踩的支撑面（Baritone 靠单独的 {@link StairsBlock}/{@link SlabBlock} 分支达到同样效果）。
     *
     * <p>本重载是结构判定：岩浆块属于危险方块，始终返回 {@code false}。
     * 需要按冻结选项允许踩岩浆块时使用 {@link #canWalkOn(World, BlockPos, boolean)}。
     */
    public static boolean canWalkOn(World world, BlockPos pos) {
        return canWalkOn(world, pos, false);
    }

    /**
     * {@link #canWalkOn(World, BlockPos)} 的可选岩浆块重载。
     *
     * @param allowWalkOnMagmaBlocks 为 {@code true} 时岩浆块可作为可站立支撑（其余危险方块仍拒绝）
     */
    public static boolean canWalkOn(World world, BlockPos pos, boolean allowWalkOnMagmaBlocks) {
        return canWalkOn(world, pos, world.getBlockState(pos), allowWalkOnMagmaBlocks);
    }

    /**
     * {@link #canWalkOn(World, BlockPos, boolean)} 的已知状态版本（避免重复读取方块状态）。
     */
    public static boolean canWalkOn(World world, BlockPos pos, BlockState state, boolean allowWalkOnMagmaBlocks) {
        if (state.isAir()) {
            return false;
        }
        if (isHazardous(state)
                && !(allowWalkOnMagmaBlocks && state.isOf(Blocks.MAGMA_BLOCK))) {
            return false; // 火/岩浆/岩浆块/蜘蛛网/细雪/蜂蜜/垂滴叶/滴水石锥等
        }
        // 纯液体方块（水/岩浆的源与流水）：被上面的 isHazardous 拦下（Blocks.WATER/Blocks.LAVA 都在危险清单里）
        // ——本模组不在水面上走，而是游泳，所以这里一律不可站立。
        // 含水方块：只有顶面仍是完整实心面（Baritone 的 isWaterloggedSolidTop）才可踩，其余含水方块不可站立。
        if (!state.getFluidState().isEmpty() && !isWaterloggedSolidTop(state)) {
            return false;
        }
        Block block = state.getBlock();
        // 栅栏/墙/玻璃板等连接型方块的碰撞盒由邻居决定，四向连接时可能铺满整格宽，
        // 不能靠通用“宽度+高度”检查判为可站立支撑面（与 Baritone 一致：FenceBlock 永不 canWalkOn）。
        if (block instanceof FenceBlock
                || block instanceof FenceGateBlock
                || block instanceof WallBlock
                || block instanceof PaneBlock
                || block instanceof TrapdoorBlock
                || block instanceof DoorBlock
                || block instanceof LadderBlock
                || block instanceof VineBlock
                || block instanceof ScaffoldingBlock
                || isClimbable(state)) {
            return false;
        }
        // Baritone canWalkOnBlockState 的 YES 清单（碰撞盒不满一格，footprint 检查会漏掉）。
        if (isBaritoneWalkOnYes(state)) {
            return true;
        }
        VoxelShape shape = state.getCollisionShape(world, pos);
        if (shape.isEmpty()) {
            return false;
        }
        double widthX = shape.getMax(Direction.Axis.X) - shape.getMin(Direction.Axis.X);
        double widthZ = shape.getMax(Direction.Axis.Z) - shape.getMin(Direction.Axis.Z);
        if (widthX < FULL_FACE_MIN || widthZ < FULL_FACE_MIN) {
            return false;
        }
        double maxY = shape.getMax(Direction.Axis.Y);
        if (maxY >= FULL_BLOCK_MIN_Y) {
            return true;
        }
        // 低矮但可踩的支撑面：底部台阶、地毯、雪层（层数 1 无碰撞时已被上面的 isEmpty 拦截）
        return isLowWalkableSupport(state);
    }

    /**
     * Baritone {@code canWalkOnBlockState} 中明确返回 YES 的方块清单（本模组取同样语义）：
     *
     * <ul>
     *   <li>杜鹃花丛（{@link AzaleaBlock}）：玩家可以站在上面；</li>
     *   <li>耕地、土径、灵魂沙：碰撞高度不到 1 格但可以踩；</li>
     *   <li>箱子、陷阱箱、末影箱：可以站在上面；</li>
     *   <li>玻璃与染色玻璃（满方块，显式放行以与 Baritone 对齐）。</li>
     * </ul>
     *
     * <p>楼梯（{@link StairsBlock}）、上半台阶、双层台阶与满方块不在此清单里，
     * 由 {@link #canWalkOn} 的“宽度 + 顶面高度”检查接受，效果与 Baritone 的分支等价。
     */
    private static boolean isBaritoneWalkOnYes(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof AzaleaBlock) {
            return true;
        }
        if (state.isOf(Blocks.FARMLAND) || state.isOf(Blocks.DIRT_PATH) || state.isOf(Blocks.SOUL_SAND)) {
            return true;
        }
        if (state.isOf(Blocks.CHEST) || state.isOf(Blocks.TRAPPED_CHEST) || state.isOf(Blocks.ENDER_CHEST)) {
            return true;
        }
        return state.isOf(Blocks.GLASS) || block instanceof StainedGlassBlock;
    }

    /**
     * 是否为地表解析时应跳过的植被（树叶、原木、竹、仙人掌、藤蔓、花草/树苗等）：
     * 这些方块可站立（树叶/原木/仙人掌碰撞盒满格）但不应被当作“地表”或目标落点。
     */
    public static boolean isSurfaceVegetation(BlockState state) {
        if (state == null) {
            return false;
        }
        Block block = state.getBlock();
        if (state.isIn(BlockTags.LEAVES) || state.isIn(BlockTags.LOGS) || state.isIn(BlockTags.SAPLINGS)) {
            return true;
        }
        if (block instanceof BambooBlock || block instanceof CactusBlock
                || block instanceof VineBlock || block instanceof PlantBlock) {
            return true;
        }
        return state.isIn(BlockTags.FLOWERS);
    }

    // ------------------------------------------------------------------
    // 门 / 可开启方块
    // ------------------------------------------------------------------

    /**
     * 是否为可开合的木门（{@link BlockTags#WOODEN_DOORS}）。
     * 对齐 Baritone {@code DoorBlock.isWoodenDoor(state)}，不含铁门与栅栏门。
     */
    public static boolean isWoodenDoor(BlockState state) {
        return state != null
                && state.getBlock() instanceof DoorBlock
                && state.isIn(BlockTags.WOODEN_DOORS);
    }

    /**
     * 门在方向 {@code side} 上是否可通行（未被门板挡住）。
     *
     * <p>对齐 Baritone {@code MovementHelper.isDoorPassable(state, side)}：
     * 关闭状态下门板位于 {@code FACING} 的反侧，{@code side} 等于 {@code FACING}
     * 表示正要穿过门板；打开后门绕铰链转到
     * {@code HINGE == LEFT ? FACING.clockwise : FACING.counterClockwise}，
     * {@code side} 等于该方向时门板仍挡路（需要点一下把门关回去让开）。
     * {@code openDoors} 中目标格取行进方向、起点格取行进反方向作为 {@code side}。</p>
     */
    public static boolean isDoorPassable(BlockState state, Direction side) {
        if (state == null || side == null || !(state.getBlock() instanceof DoorBlock)) {
            return true;
        }
        if (!state.contains(Properties.OPEN)
                || !state.contains(Properties.HORIZONTAL_FACING)
                || !state.contains(Properties.DOOR_HINGE)) {
            return true;
        }
        boolean open = state.get(Properties.OPEN);
        Direction closedFacing = state.get(Properties.HORIZONTAL_FACING);
        Direction openFacing = state.get(Properties.DOOR_HINGE) == DoorHinge.LEFT
                ? closedFacing.rotateYClockwise()
                : closedFacing.rotateYCounterclockwise();
        return side != (open ? openFacing : closedFacing);
    }

    /**
     * 是否为可手工开启的门类方块：木门（{@link BlockTags#WOODEN_DOORS}，不含铁门/铜门）或栅栏门。
     *
     * <p>寻路把这类方块的“关闭”状态也当成可通过（执行层负责开门）。Baritone 对木门直接返回
     * {@code DoorBlock.isWoodenDoor(state) ? YES : NO}、对栅栏门返回 YES（不设开关）；
     * 本模组保留 {@code allowOpenDoors} 开关：关掉时只有已经打开的门（碰撞为空）才可通行。
     */
    public static boolean isOpenableDoor(BlockState state) {
        if (state == null) {
            return false;
        }
        Block block = state.getBlock();
        if (block instanceof DoorBlock) {
            return state.isIn(BlockTags.WOODEN_DOORS);
        }
        return block instanceof FenceGateBlock;
    }

    /**
     * {@link #isOpenableDoor(BlockState)} 的坐标便捷重载。
     */
    public static boolean isOpenableDoor(World world, BlockPos pos) {
        return isOpenableDoor(world.getBlockState(pos));
    }

    // ------------------------------------------------------------------
    // 放置辅助（Baritone 的 canPlaceAgainst 思路）
    // ------------------------------------------------------------------

    /**
     * 能否“贴着这一格放方块”（对应 Baritone 的 {@code MovementHelper.canPlaceAgainst}）。
     *
     * <p>用途：桥接/垫脚时判断某个面能不能被瞄准放置。Baritone 的判定是“世界边界允许” 且
     * （{@link #isBlockNormalCube} 或玻璃 / 染色玻璃）——因为要能瞄准这一格的侧面中心，
     * 所以不包含地毯这类“理论可放、实际不好瞄”的方块。
     *
     * <p>越界安全：先检查 {@link World#isInBuildLimit(BlockPos)}（y 方向）与世界边界
     * （{@link WorldBorder#contains(BlockPos)}，等价 Baritone 的 {@code worldBorder.canPlaceAt}），
     * 任一不满足直接返回 {@code false}，不读取方块状态。
     */
    public static boolean canPlaceAgainst(World world, BlockPos pos) {
        if (!world.isInBuildLimit(pos)) {
            return false;
        }
        WorldBorder border = world.getWorldBorder();
        if (border != null && !border.contains(pos)) {
            return false;
        }
        BlockState state = world.getBlockState(pos);
        return isBlockNormalCube(world, pos, state)
                || state.isOf(Blocks.GLASS)
                || state.getBlock() instanceof StainedGlassBlock;
    }

    /**
     * 该格是否为“法线满方块”（对应 Baritone 的 {@code MovementHelper.isBlockNormalCube}）：
     * 碰撞形状是完整的 1x1x1 立方体。
     *
     * <p>排除 Baritone 同样排除的特例（它们即使碰撞盒满方块，也不适合当作可贴靠/可站立的实心块）：
     * 竹子（{@link BambooBlock}）、移动中的活塞（{@link PistonExtensionBlock}）、脚手架、
     * 潜影盒、滴水石锥、紫水晶簇。
     */
    public static boolean isBlockNormalCube(World world, BlockPos pos) {
        return isBlockNormalCube(world, pos, world.getBlockState(pos));
    }

    /**
     * {@link #isBlockNormalCube(World, BlockPos)} 的已知状态版本（避免重复读世界）。
     */
    private static boolean isBlockNormalCube(World world, BlockPos pos, BlockState state) {
        Block block = state.getBlock();
        if (block instanceof BambooBlock
                || block instanceof PistonExtensionBlock
                || block instanceof ScaffoldingBlock
                || block instanceof ShulkerBoxBlock
                || block instanceof PointedDripstoneBlock
                || block instanceof AmethystClusterBlock) {
            return false;
        }
        VoxelShape shape = state.getCollisionShape(world, pos);
        return shape != null && !shape.isEmpty() && Block.isShapeFullCube(shape);
    }

    // ------------------------------------------------------------------
    // 可替换（Baritone 的 isReplaceable 思路：这一格能不能直接占掉）
    // ------------------------------------------------------------------

    /**
     * 该格是否可被直接替换/覆盖（对应 Baritone 的 {@code MovementHelper.isReplaceable}）。
     *
     * <p>判定：空气；层数为 1 的雪（单层雪可以覆盖）；高草与大蕨（Baritone 特判的两个
     * “一碰就没”的高植物）；其余交给原版 {@code BlockState#isReplaceable()}（草、花、水、熔岩、火等）。
     */
    public static boolean isReplaceable(BlockState state) {
        if (state.isAir()) {
            return true;
        }
        Block block = state.getBlock();
        if (block instanceof SnowBlock) {
            return state.get(SnowBlock.LAYERS) == 1; // 与 Baritone 一样按“单层雪”判定
        }
        if (state.isOf(Blocks.LARGE_FERN) || state.isOf(Blocks.TALL_GRASS)) {
            return true;
        }
        return state.isReplaceable();
    }

    /**
     * {@link #isReplaceable(BlockState)} 的坐标便捷重载。
     */
    public static boolean isReplaceable(World world, BlockPos pos) {
        return isReplaceable(world.getBlockState(pos));
    }

    // ------------------------------------------------------------------
    // 可破坏 / 挖掘代价
    // ------------------------------------------------------------------

    /**
     * 该格方块能否被挖掘（近似 Baritone 的可破坏判定）。
     *
     * <p>拒绝：空气、危险方块（含岩浆/水）、任何含流体状态（含水方块/流体）、移动中的活塞、
     * 无碰撞的植物类/装饰方块、硬度 &lt; 0 的方块（基岩、屏障、传送门框等）。
     *
     * <p>另加 Baritone {@code avoidBreaking} 的两条“挖了会变糟”的规则：
     * <ol>
     *   <li>冰（{@link Blocks#ICE}）：挖掉会变成水，水流进通道会破坏后续路径并冲走玩家；</li>
     *   <li>虫蚀方块（{@link InfestedBlock}）：挖掉会放出蠹虫（明显不该挖）。</li>
     * </ol>
     *
     * <p>在此之上追加三条“破坏即危险”的安全规则（宁可绕路，也不把自己埋了/淹了）：
     * <ol>
     *   <li>方块本身是 {@link FallingBlock}（沙、砂砾、混凝土粉末、铁砧、龙蛋等）→ 不挖：
     *       这类方块被破坏后往往会让上方结构失去支撑，并触发重力坠落；</li>
     *   <li>正上方（{@code pos.up()}）是 {@link FallingBlock} → 不挖：挖掉本格会让上方的
     *       沙/砂砾在下一个 tick 落到玩家头上，见 {@link #hasFallingBlockAbove(World, BlockPos)}；</li>
     *   <li>正上方与四个水平相邻格中任意一格含非空流体状态（水/岩浆/流水，以及含水方块）→ 不挖：
     *       挖开这里等于在墙/坝上开了个口子，流体会灌进来把玩家冲走或造成伤害，
     *       见 {@link #hasAdjacentFluid(World, BlockPos)}。</li>
     * </ol>
     *
     * <p>越界（世界高度之外，由 {@link World#isInBuildLimit(BlockPos)} 判定）一律返回 {@code false}，
     * 不读取任何方块状态。
     */
    public static boolean canBreak(World world, BlockPos pos) {
        if (!world.isInBuildLimit(pos)) {
            return false; // 世界高度/边界之外：不读世界、不判定
        }
        BlockState state = world.getBlockState(pos);
        if (state.isAir()) {
            return false;
        }
        if (isHazardous(state)) {
            return false;
        }
        if (!state.getFluidState().isEmpty()) {
            return false; // 含水方块 / 流体不挖，避免破坏水/岩浆源
        }
        if (state.isOf(Blocks.MOVING_PISTON)) {
            return false;
        }
        if (state.isOf(Blocks.ICE)) {
            return false; // 挖冰会化成水（Baritone avoidBreaking）：水流会破坏后续路径
        }
        if (state.getBlock() instanceof InfestedBlock) {
            return false; // 虫蚀方块挖掉会放出蠹虫（Baritone avoidBreaking）
        }
        if (state.getBlock() instanceof FallingBlock) {
            return false; // 安全规则 1：沙/砂砾/铁砧/混凝土粉末/龙蛋等坠落方块本身不挖
        }
        if (state.getCollisionShape(world, pos).isEmpty()) {
            return false; // 草/花/火把等无碰撞方块不作为“挖掘目标”
        }
        if (state.getHardness(world, pos) < 0.0F) {
            return false; // 基岩/屏障/传送门框等硬度 < 0 的方块不可破坏
        }
        if (hasFallingBlockAbove(world, pos)) {
            return false; // 安全规则 2：正上方是坠落方块，挖了会塌落砸到玩家
        }
        // 安全规则 3：正上方或水平相邻格含流体（水/岩浆/流水/含水方块）时不挖，避免开墙后流体涌入。
        return !hasAdjacentFluid(world, pos);
    }

    /**
     * 挖开 {@code pos} 后是否会有流体流入（对齐 Baritone {@code avoidAdjacentBreaking}）：
     * 正上方任何流体都会向下灌；水平相邻的纯液体只在是源头、或非源头但下方不是液体（会水平流开）时避免；
     * 其余含水方块/流体状态也视为会蔓延。
     */
    public static boolean hasAdjacentFluid(World world, BlockPos pos) {
        BlockPos above = pos.up();
        if (world.isInBuildLimit(above)) {
            BlockState aboveState = world.getBlockState(above);
            if (!aboveState.getFluidState().isEmpty()) {
                return true;
            }
        }
        for (Direction direction : Direction.values()) {
            if (!direction.getAxis().isHorizontal()) {
                continue;
            }
            BlockPos neighbor = pos.offset(direction);
            if (!world.isInBuildLimit(neighbor)) {
                continue;
            }
            BlockState neighborState = world.getBlockState(neighbor);
            if (neighborState.getBlock() instanceof FluidBlock) {
                int level = neighborState.getFluidState().getLevel();
                if (level == FLUID_FULL_LEVEL) {
                    return true; // 源头会水平流开
                }
                BlockPos below = neighbor.down();
                if (!world.isInBuildLimit(below) || !(world.getBlockState(below).getBlock() instanceof FluidBlock)) {
                    return true; // 非源头但下方不是液体：会向侧面流
                }
            } else if (!neighborState.getFluidState().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断该格正上方（{@code pos.up()}）是否为 {@link FallingBlock}（沙、砂砾、混凝土粉末、铁砧、
     * 龙蛋等受重力影响的方块），用于 {@link #canBreak} 的“塌落砸人”安全规则。
     *
     * <p>安全理由：这类方块在失去下方支撑后会在下一次方块 tick 被转成坠落实体并砸落。寻路的
     * “破坏”动作是瞬时的，玩家（或执行层）很可能正站在被挖格子的同一列上，一旦挖开正下方的
     * 支撑，上方的沙/砂砾会在约 2 tick 内落到玩家头顶，造成窒息/挤压甚至把玩家埋住或推下悬崖。
     * 因此：只要正上方是坠落方块，就整列不开挖，交由寻路器另寻安全通路。
     *
     * <p>Baritone 在这里的做法不同：它在 {@code avoidAdjacentBreaking} 里只对“相邻格”检查
     * “无支撑的坠落方块”（{@code FallingBlock.isFree(下方)}），对正上方则允许挖掉、并把坠落方块
     * 的挖掘代价叠加进成本。本模组不做逐格坠落的成本模型，因此统一按“不挖”处理（更保守）。
     *
     * <p>越界安全：若 {@code pos.getY() + 1} 超出世界高度上限，
     * {@link World#isInBuildLimit(BlockPos)} 为 {@code false}，直接返回 {@code false}
     * （世界顶部之上不存在方块，无需读取越界坐标）。
     */
    public static boolean hasFallingBlockAbove(World world, BlockPos pos) {
        BlockPos above = pos.up();
        if (!world.isInBuildLimit(above)) {
            return false; // 世界顶部之上：没有方块，也不读取越界坐标
        }
        return world.getBlockState(above).getBlock() instanceof FallingBlock;
    }

    /**
     * 挖掉该格方块的<b>基础动作代价</b>（tick）；不可破坏时返回 {@code -1}。
     *
     * <p>组成（不含由寻路偏好配置叠加的 {@code breakBlockAdditionalPenalty}）：
     * <ul>
     *   <li>原版挖掘耗时：有玩家时用 {@code calcBlockBreakingDelta}（工具、效率、水下/空中惩罚），
     *       {@code ceil(1 / delta)}；无玩家信息时用硬度近似 {@code max(1, hardness * 20)}；</li>
     *   <li>切换工具：最佳工具不在当前快捷栏槽位时加 {@link ActionCosts#TOOL_SWITCH_COST}；</li>
     *   <li>工具耐久：按 {@link ActionCosts#TOOL_REPLACEMENT_COST} / 最大耐久均摊，
     *       只剩最后 1 点耐久时再叠加 {@link ActionCosts#TOOL_BREAK_RISK_COST}；</li>
     *   <li>掉落物：每破坏一个方块加 {@link ActionCosts#BREAK_DROP_COST}。</li>
     * </ul>
     *
     * <p>结果统一封顶到 {@value #MAX_BREAK_TICKS} tick 并保证有限，避免黑曜石等给出天文数字。
     */
    public static double breakCostTicks(ClientPlayerEntity player, ClientWorld world, BlockPos pos) {
        if (!canBreak(world, pos)) {
            return -1.0D;
        }
        BlockState state = world.getBlockState(pos);
        double ticks;
        double extra = ActionCosts.BREAK_DROP_COST;
        if (player != null) {
            // 近似 Baritone ToolSet：允许从快捷栏挑最快工具，而不是只看当前手持物。
            PlayerInventory inv = player.getInventory();
            int originalSlot = inv.selectedSlot;
            float bestDelta = state.calcBlockBreakingDelta(player, world, pos);
            int bestSlot = originalSlot;
            for (int i = 0; i < 9; i++) {
                if (i == originalSlot) {
                    continue;
                }
                inv.selectedSlot = i;
                float candidate = state.calcBlockBreakingDelta(player, world, pos);
                if (candidate > bestDelta + 1.0E-9F) {
                    bestDelta = candidate;
                    bestSlot = i;
                }
            }
            inv.selectedSlot = originalSlot;
            if (!Float.isFinite(bestDelta) || bestDelta <= 0.0F) {
                return -1.0D;
            }
            ticks = Math.ceil(1.0D / (double) bestDelta);
            if (bestSlot != originalSlot) {
                extra += ActionCosts.TOOL_SWITCH_COST;
            }
            ItemStack tool = inv.main.get(bestSlot);
            if (tool != null && !tool.isEmpty() && tool.isDamageable()) {
                int maxDamage = tool.getMaxDamage();
                if (maxDamage > 0) {
                    extra += ActionCosts.TOOL_REPLACEMENT_COST / maxDamage;
                    int remaining = maxDamage - tool.getDamage();
                    if (remaining <= 1) {
                        extra += ActionCosts.TOOL_BREAK_RISK_COST;
                    }
                }
            }
        } else {
            float hardness = state.getHardness(world, pos);
            if (hardness < 0.0F) {
                return -1.0D;
            }
            ticks = Math.max(1.0D, (double) hardness * 20.0D);
        }
        if (!Double.isFinite(ticks) || !Double.isFinite(extra)) {
            return -1.0D;
        }
        if (ticks > MAX_BREAK_TICKS) {
            ticks = MAX_BREAK_TICKS;
        }
        return ticks + extra;
    }

    // ------------------------------------------------------------------
    // 危险方块 / 内部辅助
    // ------------------------------------------------------------------

    /**
     * 危险方块：既不可作为可穿过空间，也不可作为可站立支撑。
     *
     * <p>包含：火/灵魂火、仙人掌、甜浆果丛、蜘蛛网、气泡柱、岩浆块、细雪、末地传送门、
     * 蜂蜜块、凋零玫瑰、水/岩浆方块、营火/灵魂营火、滴水石锥、大型/小型垂滴叶、岩浆炼药锅。
     *
     * <p>这份清单是本模组自己的（比 Baritone 的 {@code avoidWalkingInto} 更广：
     * 多了细雪、蜂蜜、营火、滴水石锥、垂滴叶、凋零玫瑰与岩浆炼药锅），并被
     * {@link #avoidWalkingInto(BlockState)}、{@link #canWalkOn}、{@link #canBreak} 共用。
     */
    public static boolean isHazardous(BlockState state) {
        if (state.getBlock() instanceof AbstractFireBlock) {
            return true; // 火 / 灵魂火
        }
        return state.isOf(Blocks.CACTUS)
                || state.isOf(Blocks.SWEET_BERRY_BUSH)
                || state.isOf(Blocks.COBWEB)
                || state.isOf(Blocks.BUBBLE_COLUMN)
                || state.isOf(Blocks.MAGMA_BLOCK)
                || state.isOf(Blocks.POWDER_SNOW)
                || state.isOf(Blocks.END_PORTAL)
                || state.isOf(Blocks.HONEY_BLOCK)
                || state.isOf(Blocks.WITHER_ROSE)
                || state.isOf(Blocks.WATER)
                || state.isOf(Blocks.LAVA)
                || state.isOf(Blocks.CAMPFIRE)
                || state.isOf(Blocks.SOUL_CAMPFIRE)
                || state.isOf(Blocks.POINTED_DRIPSTONE)
                || state.isOf(Blocks.BIG_DRIPLEAF)
                || state.isOf(Blocks.BIG_DRIPLEAF_STEM)
                || state.isOf(Blocks.SMALL_DRIPLEAF)
                || state.isOf(Blocks.LAVA_CAULDRON);
    }

    /**
     * 节点（脚所在格）脚底到格子底部的真实高度比例（1.0 = 满格顶部，0.5 = 底部半砖，1/16 = 地毯）。
     * 与 {@link #surfaceOffset16} 不同：后者只对低矮可踩方块记录小数偏移，普通满方块返回 0；
     * 这里把普通支撑转换为 1.0，用于比较真实脚底高度差。节点支撑是 node.down()。
     */
    public static double supportTopFraction(World world, BlockPos node) {
        if (world == null || node == null) {
            return 1.0D;
        }
        BlockPos support = node.down();
        BlockState state = world.getBlockState(support);
        if (!isLowPassableBlock(state)) {
            return 1.0D;
        }
        return surfaceOffset16(world, support, state) / 16.0D;
    }

    /** 低矮可穿过方块的顶面相对所在格底的偏移（格，0..15/16）。 */
    public static double surfaceOffset(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return 0.0D;
        }
        return surfaceOffset16(world, pos, world.getBlockState(pos)) / 16.0D;
    }

    /** 低矮可穿过方块（底部台阶、地毯、&lt;=2 层雪）的顶面相对所在格底的偏移（单位 1/16 格）。 */
    public static int surfaceOffset16(World world, BlockPos pos, BlockState state) {
        if (world == null || pos == null || !isLowPassableBlock(state)) {
            return 0;
        }
        VoxelShape shape = state.getCollisionShape(world, pos);
        if (shape.isEmpty()) {
            return 0;
        }
        double maxY = Math.min(0.9375D, shape.getMax(Direction.Axis.Y));
        return Math.max(0, Math.min(15, (int) Math.round(maxY * 16.0D)));
    }

    /**
     * 低矮“可通过”方块：底部半台阶、地毯、层数 &lt;= {@value #SNOW_LAYERS_MAX_PASSABLE} 的雪层。
     * 上半台阶/双层台阶返回 {@code false}。
     *
     * <p>对应 Baritone：{@code CarpetBlock}/{@code SnowLayerBlock} 走 MAYBE 分支，
     * 台阶则按 {@code SlabBlock.TYPE == BOTTOM} 视作可踩（Baritone 的 {@code isBottomSlab}）。
     * 与 Baritone 的两点差异（保持本模组既有行为，避免虚拟世界/测试里“下方未加载”时误判）：
     * <ul>
     *   <li>Baritone 要求地毯与雪层“下方那格可站立”才可通过，这里不查下方那格；</li>
     *   <li>Baritone 的 {@code allowWalkOnBottomSlab} 默认关闭，底部台阶在那边不算可走；这里固定按可走处理。</li>
     * </ul>
     */
    public static boolean isLowPassableBlock(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof SlabBlock) {
            return state.get(SlabBlock.TYPE) == SlabType.BOTTOM;
        }
        if (block instanceof CarpetBlock) {
            return true;
        }
        if (block instanceof SnowBlock) {
            return state.get(SnowBlock.LAYERS) <= SNOW_LAYERS_MAX_PASSABLE;
        }
        return false;
    }

    /**
     * 低矮但可站立其上的支撑面：底部半台阶、地毯、雪层（任意层数；
     * 层数 1 的雪碰撞盒为空，会在 canWalkOn 里被提前拒绝）。
     */
    private static boolean isLowWalkableSupport(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof SlabBlock) {
            return state.get(SlabBlock.TYPE) == SlabType.BOTTOM;
        }
        if (block instanceof CarpetBlock) {
            return true;
        }
        return block instanceof SnowBlock;
    }

    /**
     * 能否作为搭路/垫脚方块使用。不能只看 {@code BlockItem}：甘蔗、竹子、树苗、花、种子、
     * 火把/告示牌/门/活板门/栅栏等虽然都是可放置物品，但不能稳定站在其上方或需要特殊附着面，
     * 用它们搭路会导致“拿着甘蔗/种子反复瞄准却放不出去”。
     * 这里要求默认方块状态本身满足 {@link #canWalkOn} 的支撑条件。
     */
    public static boolean isBridgePlaceable(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        if (!(item instanceof BlockItem blockItem)) {
            return false;
        }
        if (item instanceof AliasedBlockItem
                || item instanceof TallBlockItem
                || item instanceof VerticallyAttachableBlockItem) {
            return false;
        }
        Block block = blockItem.getBlock();
        if (block instanceof PlantBlock) {
            return false; // 甘蔗、竹子苗、树苗、花、作物、仙人掌类植物等
        }
        BlockState state = block.getDefaultState();
        if (isHazardous(state)) {
            return false;
        }
        if (block instanceof FenceBlock
                || block instanceof WallBlock
                || block instanceof PaneBlock
                || block instanceof TrapdoorBlock
                || block instanceof DoorBlock
                || block instanceof FenceGateBlock
                || block instanceof LadderBlock
                || block instanceof VineBlock
                || block instanceof ScaffoldingBlock
                || isClimbable(state)) {
            return false;
        }
        if (isBaritoneWalkOnYes(state)) {
            return true;
        }
        VoxelShape shape = state.getCollisionShape(EmptyBlockView.INSTANCE, BlockPos.ORIGIN);
        if (shape.isEmpty()) {
            return false;
        }
        double widthX = shape.getMax(Direction.Axis.X) - shape.getMin(Direction.Axis.X);
        double widthZ = shape.getMax(Direction.Axis.Z) - shape.getMin(Direction.Axis.Z);
        if (widthX < FULL_FACE_MIN || widthZ < FULL_FACE_MIN) {
            return false;
        }
        double maxY = shape.getMax(Direction.Axis.Y);
        return maxY >= FULL_BLOCK_MIN_Y || isLowWalkableSupport(state);
    }
}
