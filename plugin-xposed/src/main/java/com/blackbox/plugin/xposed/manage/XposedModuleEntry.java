package com.blackbox.plugin.xposed.manage;

import java.io.File;

/**
 * 管理界面列表里的一行：模块 id、APK 文件、启用状态、作用域。
 *
 * <p>数据来源是 {@code config.json} 的 {@code modules[]}，<b>不是</b>目录里扫到的
 * APK：目录里可能有已经删掉的条目留下的孤儿 APK、也可能有用户手工放进来还没写进
 * 配置的文件。两种情况都在 {@link #getState()} / {@link #getDetail()} 里体现出来。</p>
 *
 * <p>界面只展示用户关心的三样：模块 id、APK 名、作用域，外加一行状态。native 库
 * 名单与 {@code classes.dex} 是否存在属于安装期细节，只在模块无效时以
 * {@link #getDetail()} 的形式出现，不再逐行打印。</p>
 */
public final class XposedModuleEntry {

    /** APK 文件与配置是否对得上。 */
    public enum State {
        /** 配置里有、APK 存在、能读出入口。 */
        OK,
        /** 配置里有，但 APK 文件不存在（被手工删了 / 复制失败）。 */
        APK_MISSING,
        /** 配置里有，APK 也在，但读不出 {@code assets/xposed_init}（不是合法 Xposed 模块）。 */
        INVALID
    }

    private final String id;
    private final String apkName;
    private final File apkFile;
    private final boolean enabled;
    private final String scopeText;
    private final State state;
    private final String detail;
    private final String apiVersionText;

    public XposedModuleEntry(String id, String apkName, File apkFile, boolean enabled,
                             String scopeText, State state, String detail) {
        this(id, apkName, apkFile, enabled, scopeText, state, detail, null);
    }

    public XposedModuleEntry(String id, String apkName, File apkFile, boolean enabled,
                             String scopeText, State state, String detail,
                             String apiVersionText) {
        this.id = id;
        this.apkName = apkName;
        this.apkFile = apkFile;
        this.enabled = enabled;
        this.scopeText = scopeText;
        this.state = state;
        this.detail = detail;
        this.apiVersionText = apiVersionText;
    }

    public String getId() {
        return id;
    }

    public String getApkName() {
        return apkName;
    }

    public File getApkFile() {
        return apkFile;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 作用域的可读描述，例如「全部应用」或「2 个包 / 全部进程」。 */
    public String getScopeText() {
        return scopeText;
    }

    public State getState() {
        return state;
    }

    /** 状态细节：无效模块的失败原因、缺失 APK 的期望路径。正常条目为 null。 */
    public String getDetail() {
        return detail;
    }

    /**
     * 模块接口版本的可读描述，例如 {@code API 82}；读不到时为 null。
     *
     * <p>Xposed 模块 APK 的 {@code AndroidManifest} 里有
     * {@code <meta-data android:name="xposedminversion" android:value="82"/>}，
     * 表示它针对哪个 Xposed API 编译。声明高于 82 的模块很可能用到了本框架没有的
     * 入口，这是「模块装了但不生效」最常见的原因之一。</p>
     */
    public String getApiVersionText() {
        return apiVersionText;
    }

    public boolean isBroken() {
        return state != State.OK;
    }

    @Override
    public String toString() {
        return "XposedModuleEntry{id=" + id + ", apk=" + apkName
                + ", enabled=" + enabled + ", state=" + state
                + ", api=" + apiVersionText + '}';
    }
}
