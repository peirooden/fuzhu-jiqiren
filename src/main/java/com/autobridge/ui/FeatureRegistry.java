package com.autobridge.ui;

import java.util.List;

/** 未来功能入口注册表：模块页只负责渲染，新增功能只要往这里加描述和入口即可。 */
public final class FeatureRegistry {

    public record Feature(String id, String title, String subtitle, String status, boolean available) {
    }

    private static final List<Feature> FEATURES = List.of(
            new Feature("mining", "区域挖掘", "按矿种自由组合、范围与深度自动寻路挖掘并拾取掉落物", "已启用", true),
            new Feature("supply", "自动补给", "标记箱子取物 + 合成表选品 + 2×2/3×3 自动合成", "已启用", true),
            new Feature("explore", "自动探索", "以玩家为中心探索未访问区块", "已启用", true),
            new Feature("build", "蓝图建筑施工", "读取投影模组蓝图：材料统计、缺料自动去标记箱子取料/合成、逐格放置与断点续建", "已启用", true),
            new Feature("farm", "自动农场", "种植、收割与补种循环", "计划中", false),
            new Feature("elytra", "鞘翅飞行", "航点滑翔与自动着陆", "计划中", false),
            new Feature("entity", "实体追踪", "列表选择实体并动态跟随", "已启用", true),
            new Feature("visual", "夜视与伽马", "全亮夜视渲染与伽马值调节（默认拉满）", "已启用", true)
    );

    private FeatureRegistry() {
    }

    public static List<Feature> features() {
        return FEATURES;
    }
}
