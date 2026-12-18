package com.autobridge.ui;

import java.util.List;

/** 未来功能入口注册表：模块页只负责渲染，新增功能只要往这里加描述和入口即可。 */
public final class FeatureRegistry {

    public record Feature(String id, String title, String subtitle, String status, boolean available) {
    }

    private static final List<Feature> FEATURES = List.of(
            new Feature("mining", "区域挖掘", "按范围、矿种与深度自动采集", "计划中", false),
            new Feature("explore", "自动探索", "以玩家为中心探索未访问区块", "已启用", true),
            new Feature("build", "建筑施工", "Schematic 蓝图逐格搭建与材料统计", "计划中", false),
            new Feature("farm", "自动农场", "种植、收割与补种循环", "计划中", false),
            new Feature("elytra", "鞘翅飞行", "航点滑翔与自动着陆", "计划中", false),
            new Feature("entity", "实体追踪", "列表选择实体并动态跟随", "已启用", true)
    );

    private FeatureRegistry() {
    }

    public static List<Feature> features() {
        return FEATURES;
    }
}
