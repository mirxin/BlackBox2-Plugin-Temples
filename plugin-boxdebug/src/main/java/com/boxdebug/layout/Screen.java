package com.boxdebug.layout;

import android.view.View;

/** 浮窗顶部栏的一个页面。 */
public interface Screen {

    View getView();

    void onShown();

    default void onHidden() {
    }

    /** 返回 true 表示页面自己消费了返回键。 */
    default boolean onBack() {
        return false;
    }
}
