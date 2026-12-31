package com.blackbox.plugin.xposed.config;

/**
 * {@code config.json} 里的单个模块条目。
 *
 * <p>{@code id} 是模块在框架内的唯一标识：配置文件按 id 引用模块、日志按 id 打前缀、
 * 解压目录也用 id。{@code apk} 是相对 {@code <plugin-data>/} 的文件名（默认取
 * {@code <id>.apk}），允许模块归档与 id 不一致（例如 {@code qqpatch-1.2.apk}）。</p>
 */
public final class XposedModuleConfig {

    private final String id;
    private final String apkName;
    private final boolean enabled;
    private final XposedScope scope;

    public XposedModuleConfig(String id, String apkName, boolean enabled, XposedScope scope) {
        this.id = id;
        this.apkName = apkName;
        this.enabled = enabled;
        this.scope = scope == null ? XposedScope.ALL : scope;
    }

    public String getId() {
        return id;
    }

    /** 模块 APK 的文件名（相对 {@code <plugin-data>/}）。 */
    public String getApkName() {
        return apkName;
    }

    /**
     * 配置层面的开关。与 scope 是「与」的关系：{@code enabled=false} 的条目即使
     * scope 命中也不会加载，但保留在配置里方便临时关闭而不丢作用域设置。
     */
    public boolean isEnabled() {
        return enabled;
    }

    public XposedScope getScope() {
        return scope;
    }

    @Override
    public String toString() {
        return "XposedModuleConfig{id=" + id + ", apk=" + apkName
                + ", enabled=" + enabled + ", scope=" + scope + '}';
    }
}
