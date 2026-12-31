package com.boxdebug.layout;

import com.boxdebug.core.ValueType;

import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;

/** layout 包向 DebugPanel 请求页面跳转 / 弹层的接口。 */
public interface ScreenHost {

    /** Java 空间的标签页。 */
    int TAB_SEARCH = 0;
    int TAB_FAVORITES = 1;
    int TAB_LOGS = 2;
    int TAB_SETTINGS = 3;

    /** Native 空间的标签页（与 Java 空间用同一组下标，含义按当前空间解释）。 */
    int TAB_MODULES = 0;
    int TAB_NATIVE_HOOKS = 1;
    int TAB_MEMORY = 2;

    /** 切换标签页（下标在当前空间内解释）。 */
    void showTab(int tab);

    /** 当前空间：Storage.SPACE_JAVA / Storage.SPACE_NATIVE。 */
    int getSpace();

    /** 切换 Java / Native 空间。 */
    void showSpace(int space);

    void openClassSearch(String className);

    void showMethodDetail(MethodData methodData);

    void showFieldDetail(FieldData fieldData);

    void showInfo(String title, String body);

    /** 覆盖在面板上的通用弹层。 */
    void showSheet(Sheet sheet);

    /** 跳到 Native 内存页并定位到一个地址。 */
    void openMemory(long address, ValueType type);

    /** 弹出进程选择器，让用户手动挑选唯一的调试目标。 */
    void showProcessPicker(Runnable onDone);
}
