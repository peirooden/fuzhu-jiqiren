package com.autobridge.mining;

import java.util.Objects;

import com.autobridge.path.model.Goal;
import com.autobridge.path.process.PathProcess;
import com.autobridge.path.process.PathTickContext;
import com.autobridge.path.process.PathingCommand;
import com.autobridge.path.process.PathingCommandType;

import net.minecraft.util.math.BlockPos;

/**
 * 区域挖掘的 {@link PathProcess} 适配器（对齐 Baritone {@code MineProcess.onTick}）：
 * 把 {@link MineController} 的复合目标翻译成寻路命令；同列竖挖期间返回本 tick 暂停命令。
 */
public final class MineProcess implements PathProcess {

    private final MineController controller;

    public MineProcess(MineController controller) {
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
            this.controller.onPathFailed(context.getPlayerPos());
            if (!this.controller.isActive()) {
                return new PathingCommand(null, PathingCommandType.CANCEL);
            }
        }
        if (this.controller.isShaftMining()) {
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        BlockPos playerPos = context.getPlayerPos();
        Goal goal = this.controller.updateGoal(playerPos);
        if (goal == null) {
            if (!this.controller.isActive()) {
                return null;
            }
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        return new PathingCommand(goal, PathingCommandType.REVALIDATE_GOAL_AND_PATH);
    }

    @Override
    public void onLostControl() {
        this.controller.reset();
    }
}
