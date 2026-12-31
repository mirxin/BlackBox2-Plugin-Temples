package android.content.res;

import android.util.DisplayMetrics;

import java.io.File;
import java.lang.reflect.Method;

import de.robv.android.xposed.XposedBridge;

/**
 * 模块自己的资源视图：从模块 APK 里读 {@code res/}。
 *
 * <p>模块最典型的用法（api82 官方写法，几乎每个带资源替换的模块都这么开头）：</p>
 * <pre>
 *   // initZygote 里
 *   XModuleResources modRes = XModuleResources.createInstance(startupParam.modulePath, null);
 *   // handleInitPackageResources 里
 *   resparam.res.setReplacement(R.string.app_name, modRes.fwd(R.string.module_name));
 * </pre>
 *
 * <h3>为什么必须有这个类</h3>
 * <p>模块的父加载器（{@code XposedFrameworkParentLoader}）只放行框架前缀，其余全交给
 * BootClassLoader。{@code android.content.res.XModuleResources} 不在 boot classpath
 * 里（它是 Xposed 提供的，不是 Android 的），于是模块一引用它就
 * {@code NoClassDefFoundError}，<b>整个 handleLoadPackage 直接失败、一个 hook 都挂不上</b>。
 * 真机踩到的就是 VHax：</p>
 * <pre>
 *   NoClassDefFoundError: Didn't find class "android.content.res.XModuleResources"
 *     at dev.debugger.VHax.XposedInit.handleLoadPackage(Native Method)
 * </pre>
 *
 * <h3>包名为什么是 {@code android.content.res}</h3>
 * <p>不是我们能选的 —— 官方 Xposed 就把它放在这里，模块按这个全限定名引用，改了就是
 * {@code NoClassDefFoundError}。放在同一个包还有个实际好处：{@code AssetManager} 的
 * 构造器是包级私有（{@code @hide}），只有同包才能 {@code new AssetManager()}。</p>
 *
 * <p>与官方的唯一差异：官方这里是 {@code extends Resources}，本框架是
 * {@code extends XResources}。这对模块是<b>兼容的</b>（{@code XResources} 也是
 * {@code Resources}），只是额外多给了 {@code setReplacement} 能力 —— 模块对自己的
 * 资源做替换时可以直接用。</p>
 */
public class XModuleResources extends XResources {

    private XModuleResources(AssetManager assets, DisplayMetrics metrics, Configuration config,
                             String path) {
        super(assets, metrics, config, path);
    }

    /**
     * 从 {@code path} 指向的 APK 创建资源视图。
     *
     * @param path    模块 APK 的路径（{@code StartupParam.modulePath} 或
     *                {@code LoadedXposedModule#getApk()}）
     * @param origRes 用来复制 {@link DisplayMetrics} 与 {@link Configuration} 的参考
     *                Resources，可为 {@code null}（此时用系统默认值）
     * @return 新的资源视图；{@code path} 为 null 时抛 {@link IllegalArgumentException}
     *         （与官方一致，模块依赖这个行为做前置校验）
     */
    public static XModuleResources createInstance(String path, XResources origRes) {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }

        AssetManager assets = new AssetManager();
        if (!addAssetPath(assets, path)) {
            // 路径不存在 / 不是合法 APK：仍然返回一个空资源视图，让模块继续跑。
            // 抛异常会把整个 handleLoadPackage 打断，代价远大于「资源读不到」。
            XposedBridge.log("XModuleResources: addAssetPath failed for " + path
                    + " (resources from this module will be empty)");
        }

        XModuleResources res;
        if (origRes != null) {
            res = new XModuleResources(assets, origRes.getDisplayMetrics(),
                    origRes.getConfiguration(), path);
        } else {
            // 传 null 时 Resources 内部会用系统默认的 metrics / config，
            // 与官方 Xposed 的行为一致。
            res = new XModuleResources(assets, null, null, path);
        }

        android.app.AndroidAppHelper.addActiveResource(path, res);
        return res;
    }

    /**
     * {@code AssetManager#addAssetPath(String)} 是 {@code @hide}，android.jar 里连
     * 方法声明都没有，只能反射。返回 {@code 0} 表示失败。
     */
    private static boolean addAssetPath(AssetManager assets, String path) {
        try {
            Method method = AssetManager.class.getMethod("addAssetPath", String.class);
            Object result = method.invoke(assets, path);
            return result instanceof Integer && (Integer) result != 0;
        } catch (Throwable t) {
            XposedBridge.log("XModuleResources: unable to add asset path " + path
                    + " (" + t + ')');
            return false;
        }
    }

    /** 转发到这个资源视图里的 {@code id}。 */
    public XResForwarder fwd(int id) {
        return new XResForwarder(this, id);
    }
}
