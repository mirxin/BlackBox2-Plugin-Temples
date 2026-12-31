package de.robv.android.xposed.callbacks;

/**
 * {@code IXposedHookLoadPackage} 的入口参数，对应 Xposed API 82 的
 * {@code XC_LoadPackage.LoadPackageParam}。
 *
 * <p>继承 {@link XCallback.Param} 是 api82 的既有结构（模块可能调
 * {@code lpparam.getExtra()}）；字段名与 api82 保持一致，模块代码可以原样搬过来。</p>
 */
public class XC_LoadPackage {

    /**
     * 一次「包已加载」事件的参数。
     *
     * <p>{@code appInfo} 在 api82 里叫 {@code appInfo}，类型
     * {@code android.content.pm.ApplicationInfo}，本框架一致。</p>
     */
    public static class LoadPackageParam extends XCallback.Param {
        /** 访客包名，例如 {@code cn.kuwo.player}。 */
        public String packageName;
        /** 访客进程名，例如 {@code cn.kuwo.player} 或 {@code cn.kuwo.player:push}。 */
        public String processName;
        /** 访客 APK 的类加载器：模块要 {@code Class.forName} 访客类必须用它。 */
        public ClassLoader classLoader;
        /** 访客 ApplicationInfo。 */
        public android.content.pm.ApplicationInfo appInfo;
        /** 是否是该应用的「主进程」（进程名 == 包名）。 */
        public boolean isFirstApplication;
        /** 本次加载它的模块 id（框架扩展字段，api82 没有）。 */
        public String moduleId;

        @Override
        public String toString() {
            return "LoadPackageParam{package=" + packageName
                    + ", process=" + processName
                    + ", module=" + moduleId
                    + ", first=" + isFirstApplication + '}';
        }
    }
}
