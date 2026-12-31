package com.boxdebug.layout;

import android.view.View;

/** 覆盖在面板之上的弹层。由 DebugPanel 统一持有，返回键关闭。 */
public interface Sheet {

    View getView();

    void close();
}
