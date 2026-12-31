package de.robv.android.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import de.robv.android.xposed.callbacks.XCallback;
import com.blackbox.plugin.xposed.XposedPaths;
import com.blackbox.plugin.xposed.hook.XposedHookEngine;

/**
 * 模块侧主入口，目标是与 <b>Xposed API 82</b> 的
 * {@code de.robv.android.xposed.XposedBridge} 二进制兼容。
 *
 * <h3>为什么要严格对齐 api82 的签名</h3>
 * <p>模块是按官方 api82 的 jar 编译的，调用点全部在链接期绑定到具体签名上。
 * 只要返回类型或参数类型对不上，模块一调到那个方法就 {@code NoSuchMethodError} ——
 * 现象就是「模块装了但完全不生效」。下面这些是 api82 的<b>真实</b>签名，已逐一核对：</p>
 *
 * <pre>
 *   public static final int XPOSED_BRIDGE_VERSION = 82;
 *   public static int getXposedVersion();                                  // 注意是 int
 *   public static XC_MethodHook.Unhook hookMethod(Member, XC_MethodHook);
 *   public static Set&lt;XC_MethodHook.Unhook&gt; hookAllMethods(Class, String, XC_MethodHook);
 *   public static Set&lt;XC_MethodHook.Unhook&gt; hookAllConstructors(Class, XC_MethodHook);
 *   public static Object invokeOriginalMethod(Member, Object, Object[]);
 *   public static void deoptimizeMethod(Member);
 *   public static void deoptimizeConstructor(Member);
 * </pre>
 *
 * <p>早期版本这里 {@code getXposedVersion()} 返回 {@code String}、{@code hookAllMethods}
 * 返回 {@code int}，与 api82 不符；已按上表修正。框架自己的标识改用
 * {@link #getFrameworkName()}（非 api82 成员，模块不会依赖它）。</p>
 */
public final class XposedBridge {

    /**
     * api82 的桥版本号。模块常写
     * {@code if (XposedBridge.XPOSED_BRIDGE_VERSION >= 54) ...}，
     * 值必须是 int 且不小于它期望的最低版本。
     */
    public static final int XPOSED_BRIDGE_VERSION = 82;

    private XposedBridge() {
    }

    /**
     * api82 签名：返回 {@code int} 版本号。
     *
     * <p>⚠️ 早期本框架返回过 {@code String}，那会让所有做数值比较的模块
     * {@code NoSuchMethodError}。现在恒为 {@link #XPOSED_BRIDGE_VERSION}。</p>
     */
    public static int getXposedVersion() {
        return XPOSED_BRIDGE_VERSION;
    }

    /**
     * 框架自己的标识串（<b>非</b> api82 成员，模块不会依赖它）。
     * 例如日志里区分「这是 BlackBox 的 Xposed 实现」而不是官方 Xposed。
     */
    public static String getFrameworkName() {
        return "BlackBox-Xposed (api " + XPOSED_BRIDGE_VERSION + ')';
    }

    public static void log(String text) {
        com.blackbox.plugin.xposed.XposedLog.i(text == null ? "null" : text);
    }

    public static void log(Throwable t) {
        com.blackbox.plugin.xposed.XposedLog.e("module logged an exception", t);
    }

    /**
     * Hook 一个方法或构造方法（api82 签名）。
     *
     * @throws IllegalArgumentException 目标为 null 或类型不支持
     * @throws IllegalStateException    LSPlant 拒绝了这次 hook（见日志）
     */
    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        if (hookMethod == null) {
            throw new IllegalArgumentException("hookMethod == null");
        }
        if (!(hookMethod instanceof Method) && !(hookMethod instanceof Constructor)) {
            throw new IllegalArgumentException("hookMethod must be Method or Constructor: " + hookMethod);
        }
        if (callback == null) {
            throw new IllegalArgumentException("callback == null");
        }
        return XposedHookEngine.hookMethod(hookMethod, callback);
    }

    /**
     * Hook 某个类的所有同名方法（api82 签名：返回 {@code Set<Unhook>}）。
     *
     * <p>只扫本类 {@code getDeclaredMethods()}，不含父类与接口的继承方法。
     * 单个方法 hook 失败只记日志，不影响同名的其它重载 —— 与 api82 一致。</p>
     */
    public static Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> hookClass, String methodName,
                                                          XC_MethodHook callback) {
        if (hookClass == null) {
            throw new IllegalArgumentException("hookClass == null");
        }
        Set<XC_MethodHook.Unhook> unhooks = new LinkedHashSet<>();
        for (Method method : hookClass.getDeclaredMethods()) {
            if (!method.getName().equals(methodName)) {
                continue;
            }
            try {
                unhooks.add(hookMethod(method, callback));
            } catch (Throwable t) {
                com.blackbox.plugin.xposed.XposedLog.e(
                        "hookAllMethods failed for " + hookClass.getName() + '.' + methodName, t);
            }
        }
        return unhooks;
    }

    /**
     * Hook 某个类的所有构造方法（api82 签名：返回 {@code Set<Unhook>}）。
     */
    public static Set<XC_MethodHook.Unhook> hookAllConstructors(Class<?> hookClass,
                                                               XC_MethodHook callback) {
        if (hookClass == null) {
            throw new IllegalArgumentException("hookClass == null");
        }
        Set<XC_MethodHook.Unhook> unhooks = new LinkedHashSet<>();
        for (Constructor<?> constructor : hookClass.getDeclaredConstructors()) {
            try {
                unhooks.add(hookMethod(constructor, callback));
            } catch (Throwable t) {
                com.blackbox.plugin.xposed.XposedLog.e(
                        "hookAllConstructors failed for " + hookClass.getName(), t);
            }
        }
        return unhooks;
    }

    /**
     * 直接调用原方法（api82 签名）。
     *
     * <p>注意：本实现<b>不支持</b>「已 hook 方法的原实现直调」语义 —— LSPlant 的备份方法
     * 按成员绑定，这里只能走普通反射。模块在回调内部要用原实现时，应该用
     * {@code XC_MethodHook.MethodHookParam} 暴露的语义（不调 setResult 即自动执行原方法），
     * 而不是这个函数。</p>
     *
     * @deprecated 语义不完整，仅为链接兼容保留
     */
    @Deprecated
    public static Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
            throws NullPointerException, IllegalAccessException, IllegalArgumentException,
            InvocationTargetException {
        if (method == null) {
            throw new NullPointerException("method must not be null");
        }
        if (method instanceof Method) {
            Method target = (Method) method;
            target.setAccessible(true);
            return target.invoke(thisObject, args);
        }
        if (method instanceof Constructor) {
            Constructor<?> target = (Constructor<?>) method;
            target.setAccessible(true);
            try {
                return target.newInstance(args);
            } catch (java.lang.InstantiationException e) {
                // api82 的这个方法不声明 InstantiationException；抽象类的构造方法会走到这里
                throw new IllegalArgumentException("cannot instantiate " + target, e);
            }
        }
        throw new IllegalArgumentException("method must be of type Method or Constructor");
    }

    /**
     * api82 成员。ART 的 JIT 去优化在本框架里没有对外暴露，这里只做「记录一条日志」的空实现
     * —— 调用它不会报错，但也不会真的去优化编译产物（模块一般只在调试时用）。
     */
    public static void deoptimizeMethod(Member method) {
        com.blackbox.plugin.xposed.XposedLog.d("deoptimizeMethod(" + method + ") is a no-op here");
    }

    /** 见 {@link #deoptimizeMethod(Member)}。 */
    public static void deoptimizeConstructor(Member constructor) {
        com.blackbox.plugin.xposed.XposedLog.d("deoptimizeConstructor(" + constructor + ") is a no-op here");
    }

    /**
     * 当前进程的 {@code ActivityThread}。用反射是因为
     * {@code android.app.ActivityThread} 是 @hide 类，不在 SDK 的 android.jar 里。
     *
     * @return 取不到时返回 null
     */
    public static Object getActivityThread() {
        try {
            Class<?> clazz = Class.forName("android.app.ActivityThread");
            Method method = clazz.getDeclaredMethod("currentActivityThread");
            method.setAccessible(true);
            return method.invoke(null);
        } catch (Throwable t) {
            com.blackbox.plugin.xposed.XposedLog.e("getActivityThread failed", t);
            return null;
        }
    }

    /** 模块的配置文件目录（XSharedPreferences 的根）。非 api82 成员。 */
    public static java.io.File getPrefsDir() {
        return XposedPaths.prefsDir();
    }

    /** 框架回调优先级常量转发，方便模块写 {@code XposedBridge.PRIORITY_DEFAULT}。 */
    public static final int PRIORITY_DEFAULT = XCallback.PRIORITY_DEFAULT;
}
