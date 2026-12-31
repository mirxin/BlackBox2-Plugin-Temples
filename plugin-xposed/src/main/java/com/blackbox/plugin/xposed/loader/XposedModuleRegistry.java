package com.blackbox.plugin.xposed.loader;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import de.robv.android.xposed.XposedBridge;
import com.blackbox.plugin.xposed.XposedLog;

/**
 * 本进程里已加载的模块表。
 *
 * <p>只增不减（与插件系统一致：类已经加载进进程，卸载没有意义）。同一模块同一进程
 * 只加载一次；不同进程各自持有一份，互不影响。</p>
 */
public final class XposedModuleRegistry {

    private static final List<LoadedXposedModule> LOADED = new ArrayList<>();

    private XposedModuleRegistry() {
    }

    /**
     * 加载一个模块，并记录到表里。
     *
     * @return 新加载的模块；已加载过或加载失败返回 null
     */
    public static synchronized LoadedXposedModule load(String moduleId, File apk,
                                                       String guestPackageName,
                                                       String guestProcessName) {
        LoadedXposedModule existing = find(moduleId);
        if (existing != null) {
            return null;
        }
        XposedLog.d("loading module " + moduleId + " from " + apk
                + " for " + guestPackageName + '/' + guestProcessName);
        // native 侧已由 VMCore.load() 初始化（libvmcore.so 的 JNI_OnLoad 调 InitLsplant）。
        // 这里只判断一下类是否可用，避免模块 load 到一半才在 hook 时 NPE。
        LoadedXposedModule module = XposedModuleLoader.load(moduleId, apk);
        if (module == null) {
            return null;
        }
        LOADED.add(module);
        return module;
    }

    public static synchronized LoadedXposedModule find(String moduleId) {
        for (LoadedXposedModule module : LOADED) {
            if (module.getModuleId().equals(moduleId)) {
                return module;
            }
        }
        return null;
    }

    public static synchronized List<LoadedXposedModule> getLoadedModules() {
        return Collections.unmodifiableList(new ArrayList<>(LOADED));
    }

    /** 已装载模块的 id 集合（调试 / UI 展示用）。 */
    public static synchronized java.util.Set<String> getLoadedModuleIds() {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        for (LoadedXposedModule module : LOADED) {
            ids.add(module.getModuleId());
        }
        return Collections.unmodifiableSet(ids);
    }

    /** XposedBridge 是否已被框架提供（模块侧自检用）。 */
    public static boolean isFrameworkAvailable() {
        try {
            return XposedBridge.class != null;
        } catch (Throwable t) {
            return false;
        }
    }
}
