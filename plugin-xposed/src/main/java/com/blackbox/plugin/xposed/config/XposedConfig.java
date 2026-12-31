package com.blackbox.plugin.xposed.config;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code <plugin-data>/config.json} 的内存模型。
 *
 * <p>配置是<b>整宿主共享</b>的：每个访客进程启动时都会重新读一次，按
 * {@link XposedModuleConfig#getScope()} 过滤出「本进程该加载的模块」。文件不存在
 * 或解析失败时得到 {@link #empty()}（= 不加载任何模块），不会让进程启动失败 ——
 * Xposed 支持是可选能力，配置坏了只应打日志。</p>
 *
 * <p>JSON schema（完整说明见 {@code Bcore/box-xposed/README.md}）：</p>
 * <pre>
 * {
 *   "apiVersion": 1,
 *   "enabled": true,
 *   "modules": [
 *     {
 *       "id": "qqpatch",
 *       "apk": "qqpatch.apk",
 *       "enabled": true,
 *       "scope": { "packages": ["com.tencent.mobileqq"], "processes": ["*"] }
 *     }
 *   ]
 * }
 * </pre>
 */
public final class XposedConfig {

    /** 配置格式版本，当前只有 1。 */
    public static final int API_VERSION = 1;

    private static final XposedConfig EMPTY = new XposedConfig(
            0, false, Collections.<XposedModuleConfig>emptyList(), null);

    private final int apiVersion;
    private final boolean enabled;
    private final List<XposedModuleConfig> modules;
    private final File source;

    public XposedConfig(int apiVersion, boolean enabled,
                        List<XposedModuleConfig> modules, File source) {
        this.apiVersion = apiVersion;
        this.enabled = enabled;
        this.modules = modules == null
                ? Collections.<XposedModuleConfig>emptyList() : new ArrayList<>(modules);
        this.source = source;
    }

    /**
     * 空配置：{@code enabled=false} 且没有模块。配置文件缺失时用它，
     * 调用方无需再做空判断。
     */
    public static XposedConfig empty() {
        return EMPTY;
    }

    public int getApiVersion() {
        return apiVersion;
    }

    /** 总开关。{@code false} 时即使模块条目 enabled 也不加载任何模块。 */
    public boolean isEnabled() {
        return enabled;
    }

    public List<XposedModuleConfig> getModules() {
        return Collections.unmodifiableList(modules);
    }

    /** 配置来源文件；{@link #empty()} 时是最后一次尝试读取的路径（可能为 null）。 */
    public File getSource() {
        return source;
    }

    /**
     * 本进程该加载的模块：总开关开 + 条目开 + scope 命中。
     *
     * <p>这里<b>不</b>检查 APK 是否存在 —— 那是装载层的事（`XposedSupport.install`
     * 会对每个候选模块检查并打日志），配置层保持纯粹。</p>
     */
    public List<XposedModuleConfig> resolveFor(String guestPackageName, String guestProcessName) {
        List<XposedModuleConfig> resolved = new ArrayList<>();
        if (!enabled) {
            return resolved;
        }
        for (XposedModuleConfig module : modules) {
            if (!module.isEnabled()) {
                continue;
            }
            if (!module.getScope().matches(guestPackageName, guestProcessName)) {
                continue;
            }
            resolved.add(module);
        }
        return resolved;
    }

    public XposedModuleConfig findModule(String id) {
        for (XposedModuleConfig module : modules) {
            if (module.getId().equals(id)) {
                return module;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return "XposedConfig{apiVersion=" + apiVersion + ", enabled=" + enabled
                + ", modules=" + modules + '}';
    }
}
