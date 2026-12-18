package com.autobridge.ui;

import java.util.HashMap;
import java.util.Map;

/** 很轻量的按 key 平滑动画表（hover / 选中 / toggle 进度）。 */
public final class UiAnimator {

    private final Map<String, Float> values = new HashMap<>();
    private final Map<String, Float> targets = new HashMap<>();

    public float update(String key, float target) {
        float cur = values.getOrDefault(key, target);
        cur += (target - cur) * 0.28F;
        if (Math.abs(target - cur) < 0.01F) {
            cur = target;
        }
        values.put(key, cur);
        targets.put(key, target);
        return cur;
    }

    public float get(String key) {
        return values.getOrDefault(key, 0.0F);
    }
}
