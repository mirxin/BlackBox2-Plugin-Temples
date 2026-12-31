package com.blackbox.plugin.xposed.loader;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dalvik.system.DexClassLoader;

import de.robv.android.xposed.IXposedHookInitPackageResources;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;

/**
 * 一个已加载完成的 Xposed 模块：配置、类加载器、以及 {@code assets/xposed_init}
 * 里声明的全部入口实例。
 *
 * <p>入口按接口分组保存。一个模块类可以同时实现多个入口接口（真实 Xposed 允许，
 * 常见写法是拆成几个类），所以分组里存的是<b>实例列表</b>而不是单例。</p>
 */
public final class LoadedXposedModule {

    private final String moduleId;
    private final File apk;
    private final DexClassLoader classLoader;
    private final String[] entryClassNames;
    private final List<IXposedHookLoadPackage> loadPackageHooks = new ArrayList<>();
    private final List<IXposedHookZygoteInit> zygoteHooks = new ArrayList<>();
    private final List<IXposedHookInitPackageResources> resourceHooks = new ArrayList<>();
    private boolean zygoteInitialized;

    LoadedXposedModule(String moduleId, File apk, DexClassLoader classLoader,
                       String[] entryClassNames) {
        this.moduleId = moduleId;
        this.apk = apk;
        this.classLoader = classLoader;
        this.entryClassNames = entryClassNames == null ? new String[0] : entryClassNames;
    }

    public String getModuleId() {
        return moduleId;
    }

    public File getApk() {
        return apk;
    }

    public DexClassLoader getClassLoader() {
        return classLoader;
    }

    public String[] getEntryClassNames() {
        return entryClassNames.clone();
    }

    public List<IXposedHookLoadPackage> getLoadPackageHooks() {
        return Collections.unmodifiableList(loadPackageHooks);
    }

    public List<IXposedHookZygoteInit> getZygoteHooks() {
        return Collections.unmodifiableList(zygoteHooks);
    }

    public List<IXposedHookInitPackageResources> getResourceHooks() {
        return Collections.unmodifiableList(resourceHooks);
    }

    void addLoadPackageHook(IXposedHookLoadPackage hook) {
        loadPackageHooks.add(hook);
    }

    void addZygoteHook(IXposedHookZygoteInit hook) {
        zygoteHooks.add(hook);
    }

    void addResourceHook(IXposedHookInitPackageResources hook) {
        resourceHooks.add(hook);
    }

    /** {@code initZygote} 每个进程只调用一次，这里记录是否已调用。 */
    public boolean isZygoteInitialized() {
        return zygoteInitialized;
    }

    public void markZygoteInitialized() {
        zygoteInitialized = true;
    }

    public boolean hasAnyHook() {
        return !loadPackageHooks.isEmpty() || !zygoteHooks.isEmpty() || !resourceHooks.isEmpty();
    }

    @Override
    public String toString() {
        return "LoadedXposedModule{id=" + moduleId + ", apk=" + apk.getName() + '}';
    }
}
