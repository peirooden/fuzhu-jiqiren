package com.autobridge.supply;

import java.util.Objects;

import com.autobridge.path.model.GoalNear;
import com.autobridge.path.process.PathProcess;
import com.autobridge.path.process.PathTickContext;
import com.autobridge.path.process.PathingCommand;
import com.autobridge.path.process.PathingCommandType;

import net.minecraft.util.math.BlockPos;

/**
 * 自动补给的 {@link PathProcess} 适配器：只负责把“当前该去哪个标记补给箱”翻译成寻路目标；
 * 开箱、取物、合成由 {@link SupplyController} 在 PathController 的本地阶段/界面回调里执行。
 */
public final class SupplyProcess implements PathProcess {

    private final SupplyController controller;

    public SupplyProcess(SupplyController controller) {
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    @Override
    public boolean isActive() {
        return this.controller.isActive();
    }

    @Override
    public String displayName() {
        return this.controller.displayName();
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        return onTick(new PathTickContext(calcFailed, isSafeToCancel));
    }

    @Override
    public PathingCommand onTick(PathTickContext context) {
        if (!this.controller.isActive()) {
            return null;
        }
        if (context.isCalcFailed()) {
            this.controller.onPathFailed();
            if (!this.controller.isActive()) {
                return new PathingCommand(null, PathingCommandType.CANCEL);
            }
        }
        SupplyController.ChestTarget target = this.controller.pathTarget();
        if (target == null) {
            return null;
        }
        BlockPos pos = target.pos();
        return new PathingCommand(
                new GoalNear(pos.getX(), pos.getY(), pos.getZ(), 2.4D),
                PathingCommandType.FORCE_REVALIDATE_GOAL_AND_PATH);
    }

    @Override
    public void onLostControl() {
        // reset 由 PathController.resetAll 统一触发；这里不提前清空，避免收尾文案丢失。
    }
}
