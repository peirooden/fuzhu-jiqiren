package com.autobridge.mining;

import com.autobridge.path.model.PathBlockRules;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EmptyBlockView;
import net.minecraft.world.World;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * 区域挖掘的目标方块/掉落物过滤规则（纯函数）。
 *
 * <p>两种预设：
 * <ul>
 *   <li>{@link Mode#ORES}：只挖矿石（煤/铁/铜/金/红石/青金石/钻石/绿宝石/下界金矿/下界石英/远古残骸）；</li>
 *   <li>{@link Mode#ALL}：挖范围内所有可挖的实心方块（排除空气/流体/危险方块/无碰撞植物/不可破坏方块/冰）。</li>
 * </ul>
 *
 * <p>可破坏判定与寻路/执行器共用 {@link MineRules#plausibleToBreak(World, BlockPos)}
 * （底层为 {@link PathBlockRules#canBreak(World, BlockPos)}），避免选中实际挖不动的方块。
 * {@link #matchesState(BlockState)} 只做状态级预筛，供区块扫描器的 section 级快速过滤使用。</p>
 */
public final class MineFilter {

    public enum Mode {
        ORES("ores", "矿石"),
        ALL("all", "全部方块");

        private final String id;
        private final String label;

        Mode(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String id() {
            return this.id;
        }

        public String label() {
            return this.label;
        }

        public static Mode tryParse(String raw) {
            if (raw == null) {
                return null;
            }
            String s = raw.trim().toLowerCase(java.util.Locale.ROOT);
            for (Mode m : values()) {
                if (m.id.equals(s)) {
                    return m;
                }
            }
            return null;
        }
    }

    private final Mode mode;
    private final Set<MineOre> ores;

    private MineFilter(Mode mode, Collection<MineOre> ores) {
        this.mode = mode == null ? Mode.ORES : mode;
        EnumSet<MineOre> copy = EnumSet.noneOf(MineOre.class);
        if (ores != null) {
            copy.addAll(ores);
        }
        this.ores = Collections.unmodifiableSet(copy);
    }

    public static MineFilter of(Mode mode) {
        return new MineFilter(mode, EnumSet.allOf(MineOre.class));
    }

    public static MineFilter of(Mode mode, Collection<MineOre> ores) {
        return new MineFilter(mode, ores);
    }

    public static MineFilter ofOres(Collection<MineOre> ores) {
        return new MineFilter(Mode.ORES, ores);
    }

    public Mode mode() {
        return this.mode;
    }

    public Set<MineOre> ores() {
        return this.ores;
    }

    /** 仅基于方块状态（不读世界）的预筛：区块 section 级 hasAny 使用。 */
    public boolean matchesState(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        if (PathBlockRules.isHazardous(state)) {
            return false;
        }
        if (state.isOf(Blocks.ICE)) {
            return false; // 挖冰会化成水
        }
        if (MineRules.isFalling(state)) {
            return false;
        }
        if (state.getCollisionShape(EmptyBlockView.INSTANCE, BlockPos.ORIGIN).isEmpty()) {
            return false; // 草/花/火把等无碰撞方块不挖
        }
        if (this.mode == Mode.ORES) {
            return isOreSelected(state);
        }
        return true;
    }

    /** 该位置的方块是否是本区域挖掘的目标。 */
    public boolean matches(World world, BlockPos pos, BlockState state) {
        if (world == null || pos == null || state == null) {
            return false;
        }
        if (!matchesState(state)) {
            return false;
        }
        if (state.getHardness(world, pos) < 0.0F) {
            return false; // 基岩/屏障/传送门框等不可破坏
        }
        if (this.mode == Mode.ORES && !isOreSelected(state)) {
            return false;
        }
        return MineRules.plausibleToBreak(world, pos);
    }

    /** 掉落物（ItemStack）是否匹配所选矿种；全部方块模式下由调用方按掉落位置限定范围。 */
    public boolean matchesDrop(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (this.mode == Mode.ALL) {
            return true;
        }
        for (MineOre ore : this.ores) {
            if (ore.matchesDrop(stack)) {
                return true;
            }
        }
        return false;
    }

    private boolean isOreSelected(BlockState state) {
        for (MineOre ore : this.ores) {
            if (ore.matches(state)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isOre(BlockState state) {
        for (MineOre ore : MineOre.values()) {
            if (ore.matches(state)) {
                return true;
            }
        }
        return false;
    }
}
