package android.app;

import android.content.res.Resources;

import java.util.HashMap;
import java.util.Map;

/**
 * 当前应用信息的辅助入口。
 *
 * <p>类名与包名 {@code android.app.AndroidAppHelper} 是 api82 的既定 ABI，模块按这个
 * 全限定名引用，不能改（官方注释原话：「For historical reasons, this class is in the
 * {@code android.app} package. It can't be moved without breaking compatibility with
 * existing modules.」）。</p>
 *
 * <h3>本框架实现了哪些</h3>
 * <p>只实现模块真正会用到的两件事：</p>
 * <ul>
 *   <li>{@link #addActiveResource(String, Resources)} —— {@code XModuleResources}
 *       创建后登记，供 {@link #getActiveResource(String)} 反查；</li>
 *   <li>{@link #currentApplication()} —— 访客 Application 实例。</li>
 * </ul>
 * <p>官方那些 {@code currentActivityThread()} / {@code currentPackageName()} /
 * {@code getApplicationInfo()} 等基于 {@code ActivityThread} 反射的方法<b>没有实现</b>：
 * 本框架是虚拟化环境，{@code ActivityThread} 里看到的是宿主的信息而不是访客的，
 * 照抄会给出<b>错的答案</b>。与其返回错值，不如让模块在链接期就发现不支持。</p>
 */
public final class AndroidAppHelper {

    /** APK 路径 → 该路径对应的模块资源视图。 */
    private static final Map<String, Resources> sActiveResources = new HashMap<>();

    private AndroidAppHelper() {
    }

    /**
     * 登记一个「从某个 APK 路径加载出来的资源视图」。
     *
     * <p>由 {@code XModuleResources.createInstance} 调用，模块一般不直接调。</p>
     */
    public static void addActiveResource(String path, Resources res) {
        if (path == null) {
            return;
        }
        synchronized (sActiveResources) {
            sActiveResources.put(path, res);
        }
    }

    /** 反查某个 APK 路径对应的资源视图；没有登记过返回 null。 */
    public static Resources getActiveResource(String path) {
        if (path == null) {
            return null;
        }
        synchronized (sActiveResources) {
            return sActiveResources.get(path);
        }
    }

    /**
     * 访客的 {@code Application} 实例。
     *
     * <p>由插件的 {@code ClientEntry} 在
     * {@code PluginEvent.AFTER_APPLICATION_CREATE} 时注入 —— 本框架没有 zygote，
     * 拿不到官方的 {@code ActivityThread.mInitialApplication}。</p>
     *
     * @return 访客 Application；还没创建时为 null
     */
    public static android.app.Application currentApplication() {
        return sApplication;
    }

    private static volatile android.app.Application sApplication;

    /** 由插件内部调用，注入当前访客的 Application。 */
    public static void setCurrentApplication(android.app.Application application) {
        sApplication = application;
    }
}
