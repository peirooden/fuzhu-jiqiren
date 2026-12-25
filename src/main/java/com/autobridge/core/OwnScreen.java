package com.autobridge.core;

/**
 * 标记本模组自己打开的界面（寻路面板 {@link AbScreen} 与 AbridgeMap 全屏地图等），
 * 用于判断“当前开着自己的界面”：寻路继续 tick、搭路暂停但不结束、控制桥放行。
 */
public interface OwnScreen {
}
