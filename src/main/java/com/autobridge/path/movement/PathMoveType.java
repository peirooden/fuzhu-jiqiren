package com.autobridge.path.movement;

/**
 * 寻路移动类型：把一个路径段（相邻两个路径点 {@code from -> to}）归类成 Baritone 式的 Movement 家族，
 * 供执行分派、成本前瞻（{@code MovementLookahead}）、疾跑规划（{@code SprintPlanner}）与调试使用。
 *
 * <p>分类完全由路径几何 + 当前世界状态推导（见 {@link PathMoveClassifier}），不依赖搜索器内部状态，
 * 因此规划出来的路径、局部重算后的路径、以及“拼接”进来的预规划路径都可以用同一套规则重新分类。
 */
public enum PathMoveType {

    /** 同层直走（4 向 1 格）。 */
    TRAVERSE,

    /** 上台阶（4 向 +1）。 */
    ASCEND,

    /** 下台阶（4 向 -1）。 */
    DESCEND,

    /** 下落（4 向，落差 >= 2，Baritone MovementFall）。 */
    FALL,

    /** 同层对角（1,1,0）。 */
    DIAGONAL,

    /** 对角上升（1,1,+1）。 */
    DIAGONAL_ASCEND,

    /** 对角下降（1,1,-1）。 */
    DIAGONAL_DESCEND,

    /** 同层跑酷（水平 >= 2 格，落脚点已有支撑）。 */
    PARKOUR,

    /** 跑酷上跳（水平 >= 2 格且 +1，落脚点已有支撑）。 */
    PARKOUR_ASCEND,

    /** 跑酷落点需要先垫方块（Baritone parkourPlace）。 */
    PARKOUR_PLACE,

    /** 同列柱式上搭（+1，脚下需要放方块垫脚）。 */
    PILLAR,

    /** 同列向下挖掘（-1）。 */
    DOWNWARD,

    /** 沿梯子/藤蔓/脚手架向上。 */
    CLIMB_UP,

    /** 沿梯子/藤蔓/脚手架向下。 */
    CLIMB_DOWN,

    /** 水中移动（游泳/涉水，目标格或目标上方是水）。 */
    SWIM,

    /** 无法归类（同列跨多格、跨度过大等异常段）。 */
    UNKNOWN;

    /** 是否攀爬段。 */
    public boolean isClimb() {
        return this == CLIMB_UP || this == CLIMB_DOWN;
    }

    /** 是否游泳段。 */
    public boolean isSwim() {
        return this == SWIM;
    }

    /** 是否跑酷家族（含落点放置）。 */
    public boolean isParkour() {
        return this == PARKOUR || this == PARKOUR_ASCEND || this == PARKOUR_PLACE;
    }

    /** 是否下落段。 */
    public boolean isFall() {
        return this == FALL;
    }

    /** 是否对角段。 */
    public boolean isDiagonal() {
        return this == DIAGONAL || this == DIAGONAL_ASCEND || this == DIAGONAL_DESCEND;
    }

    /** 是否同列竖直段（攀爬/柱式/向下）。 */
    public boolean isVertical() {
        return this == PILLAR || this == DOWNWARD || isClimb();
    }

    /** 是否净上升。 */
    public boolean ascends() {
        return this == ASCEND || this == DIAGONAL_ASCEND || this == PARKOUR_ASCEND
                || this == PILLAR || this == CLIMB_UP;
    }

    /** 是否净下降。 */
    public boolean descends() {
        return this == DESCEND || this == DIAGONAL_DESCEND || this == FALL
                || this == DOWNWARD || this == CLIMB_DOWN;
    }

    /** 是否“上台阶”类（需要起跳），用于疾跑衔接判断。 */
    public boolean isStepUp() {
        return this == ASCEND || this == DIAGONAL_ASCEND || this == PARKOUR_ASCEND;
    }
}
