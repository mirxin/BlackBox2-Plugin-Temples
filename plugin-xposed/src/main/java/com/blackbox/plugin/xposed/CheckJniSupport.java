package com.blackbox.plugin.xposed;

import android.util.Log;

import java.io.File;

/**
 * 关闭本进程的 ART CheckJNI（{@code -Xcheck:jni}）。
 *
 * <h3>为什么 Xposed 插件必须做这件事</h3>
 * <p>宿主 APK 是 debuggable 包，AMS 的 {@code ProcessList} 因此给进程的 runtimeFlags
 * 加上 {@code Zygote.DEBUG_ENABLE_CHECKJNI}，访客进程一启动就带着 CheckJNI。
 * 而 Xposed 模块的 native 代码普遍不是 CheckJNI-clean 的 —— 真机踩到的就是
 * VHax（{@code libsdhbd.so}）在 {@code handleLoadPackage} 里用
 * {@code CallVoidMethod} 调 {@code Throwable.initCause}（声明返回 {@code Throwable}）：</p>
 *
 * <pre>
 * JNI DETECTED ERROR IN APPLICATION: the return type of CallVoidMethodV does not match
 * java.lang.Throwable java.lang.Throwable.initCause(java.lang.Throwable)
 *     in call to CallVoidMethodV
 *     from void dev.debugger.VHax.XposedInit.handleLoadPackage(...)
 * → Fatal signal 6 (SIGABRT)
 * </pre>
 *
 * <p>abort 发生在 ART 的 {@code CheckMethodAndSig}，也就是<b>进入 Java 之前</b>，
 * 所以 {@code XposedSupport} 里那圈 {@code try/catch (Throwable)} 接不住，整个访客
 * 进程直接死掉。关掉 CheckJNI 后这条调用按普通 JNI 语义执行（方法照常被调用、
 * 返回值被忽略），模块正常跑完。</p>
 *
 * <p>这也正是真实环境里的样子：CheckJNI 只对 debuggable 应用打开，正常发布的应用
 * 进程没有它；虚拟化只是把宿主的 debuggable 属性传染给了访客，这里把它恢复原状。</p>
 *
 * <h3>加载时机</h3>
 * <p>必须在任何模块入口被调用<b>之前</b>完成 —— 落点是 {@code ClientEntry.onLoad}
 * （插件在虚拟进程里被加载时立即执行，早于第一次 {@code BEFORE_APPLICATION_CREATE}
 * 派发），否则模块 native 库里的第一条越界 JNI 调用就会 abort。native 库加载失败时
 * 不影响插件其余功能，只记一条 ERROR，并在 {@code XposedSupport} 里补一条
 * {@code [loader]} 警告。</p>
 */
public final class CheckJniSupport {

    private static final String TAG = "XposedCheckJni";
    private static final String LIBRARY = "libxposed.so";

    /** 已尝试过加载 native 库（成功或失败都只试一次）。 */
    private static boolean loaded;
    /** 本进程的 CheckJNI 是否已确实关闭。 */
    private static boolean disabled;
    /** 插件解包目录，首次 {@link #disable(File)} 时记下来，后续传 null 也能重试。 */
    private static File directory;

    private CheckJniSupport() {
    }

    /**
     * 加载 native 库并关闭 CheckJNI。幂等，重复调用直接返回上次结果。
     *
     * @param pluginDir 插件目录（{@code PluginApi#getPluginDir()}），native 库在
     *                  {@code lib/arm64-v8a/libxposed.so}
     * @return true 表示本进程的 CheckJNI 已关闭
     */
    public static synchronized boolean disable(File pluginDir) {
        if (pluginDir != null) {
            directory = pluginDir;
        }
        if (loaded) {
            return disabled;
        }
        if (directory == null) {
            // 还没拿到插件目录：不动状态，留给下一次带目录的调用重试
            Log.w(TAG, "plugin dir is null, defer loading " + LIBRARY);
            return false;
        }
        loaded = true;
        File library = new File(directory, "lib/arm64-v8a/" + LIBRARY);
        try {
            // 只能 System.load(绝对路径)：插件的 native 目录不在宿主的
            // nativeLibraryDirectories 里，loadLibrary 找不到。
            System.load(library.getAbsolutePath());
            disabled = native_disableCheckJni();
            if (!disabled) {
                Log.e(TAG, "unable to disable CheckJNI; modules whose native code is not "
                        + "CheckJNI-clean may abort this process");
            } else if (queryCheckJniEnabled() == Boolean.TRUE) {
                // native 侧说成功、VMRuntime 仍报开启：说明换掉的只是当前线程的函数表，
                // 或者 ART 版本对不上。不改变 disabled（当前线程确实已经安全），只提示。
                Log.w(TAG, "VMRuntime still reports CheckJNI enabled; only the calling thread "
                        + "was switched to the unchecked JNI table");
            }
        } catch (Throwable t) {
            // Xposed 是可选能力：native 库加载失败只记日志，Java 侧模块照常加载
            Log.e(TAG, "unable to load " + library, t);
            disabled = false;
        }
        return disabled;
    }

    /** 本进程的 CheckJNI 是否已关闭（未加载 native 库时为 false）。 */
    public static boolean isDisabled() {
        return disabled;
    }

    /**
     * 用 {@code dalvik.system.VMRuntime#isCheckJniEnabled()} 复核状态。
     *
     * <p>这是 ART 自己暴露的唯一只读入口（{@code VMRuntime_isCheckJniEnabled}），
     * 走反射是因为它是 {@code @hide} 的。取不到时返回 {@code null}（不判失败）。</p>
     */
    public static Boolean queryCheckJniEnabled() {
        try {
            Class<?> vmRuntimeClass = Class.forName("dalvik.system.VMRuntime");
            Object vmRuntime = vmRuntimeClass.getMethod("getRuntime").invoke(null);
            Object enabled = vmRuntimeClass.getMethod("isCheckJniEnabled").invoke(vmRuntime);
            return enabled instanceof Boolean ? (Boolean) enabled : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static native boolean native_disableCheckJni();
}
