package com.autobridge.ui;

import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import com.autobridge.core.OwnScreen;

/**
 * 本模组自己打开的界面（寻路面板等）的公共基类。
 *
 * <p>只做两件事：记住父界面，以及关闭时回到父界面。外部可以用
 * {@code screen instanceof OwnScreen} 判断“当前开着自己的界面”（例如用来暂停搭路）。</p>
 */
public abstract class AbScreen extends Screen implements OwnScreen {

    protected final Screen parent;

    protected AbScreen(Text title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }
}
