package com.kirito.plugin;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import xin.micro.blackbox.lsplant.HookCallback;
import xin.micro.blackbox.lsplant.HookHandle;
import xin.micro.blackbox.lsplant.LSPlantHook;

/**
 * 让 BlackBox 生成的动态代理“看起来”仍然属于系统原本的类。
 * ...（注释不变，此处省略）
 */
public final class ClassNameCompat {
    private static final String TAG = "ClassNameCompat";

    /** 代理 Class -> 被冒充的真实类名。 */
    private static final Map<Class<?>, String> PROXY_NAMES = new ConcurrentHashMap<>();

    private static volatile boolean installed;

    private ClassNameCompat() {
    }

    /**
     * 登记一个需要伪装类名的代理类。
     *
     * @param proxyClass    BlackBox 生成的动态代理类（{@code ...$ProxyN}）
     * @param originalClass 它替换掉的真实类（{@code ...$Stub$Proxy}）
     */
    public static void register(Class<?> proxyClass, Class<?> originalClass) {
        if (proxyClass == null || originalClass == null || proxyClass == originalClass) {
            return;
        }
        register(proxyClass, originalClass.getName());
    }

    public static void register(Class<?> proxyClass, String realName) {
        if (proxyClass == null || realName == null || realName.isEmpty()) {
            return;
        }
        if (realName.equals(proxyClass.getName())) {
            return;
        }
        // 原始对象本身就是代理（嵌套 hook）时不要套娃。
        // if (realName.contains("$Proxy")) {
        //     Log.d(TAG, "skip register nested proxy: " + proxyClass.getName()
        //             + " -> " + realName);
        //     return;
        // }
        String previous = PROXY_NAMES.put(proxyClass, realName);
        // if (previous == null) {
        //     Log.i(TAG, "register class name spoof: " + proxyClass.getName()
        //             + " -> " + realName);
        // } else if (!previous.equals(realName)) {
        //     Log.w(TAG, "update class name spoof: " + proxyClass.getName()
        //             + " : " + previous + " -> " + realName);
        // } else {
        //     Log.v(TAG, "duplicate register ignored: " + proxyClass.getName()
        //             + " -> " + realName);
        // }
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;

        Log.i(TAG, "install ClassNameCompat, hooking Class name methods");

        // 说明：旧体系里「塞进 ServiceManager.sCache / 直接暴露出去的 android.os.Binder 外壳」
        // 是 xin.micro.blackbox.client.hook.BinderProxy，曾打算把它也伪装成 android.os.BinderProxy。
        // 那套动态代理路线已经整体删除（所有服务改走 native binder 拦截），这个类不存在了。

        hookClassNameMethod("getName", Kind.NAME);
        hookClassNameMethod("getTypeName", Kind.TYPE_NAME);
        hookClassNameMethod("getCanonicalName", Kind.CANONICAL);
        hookClassNameMethod("getSimpleName", Kind.SIMPLE);
        hookClassNameMethod("toString", Kind.TO_STRING);
    }

    private static void hookClassNameMethod(String methodName, final Kind kind) {
        try {
            Method method = Class.class.getDeclaredMethod(methodName);
            if (LSPlantHook.isHooked(method)) {
                Log.d(TAG, "Class." + methodName + " already hooked, skip");
                return;
            }
            LSPlantHook.hookMethod(method, new HookCallback() {
                @Override
                public Object onHooked(HookHandle handle, Object receiver, Object[] args) throws Throwable {
                    String spoofed = spoof(receiver, kind);
                    if (spoofed != null) {
                        return spoofed;
                    }
                    return handle.invokeOriginal(receiver, args);
                }
            });
            Log.i(TAG, "hooked Class." + methodName);
        } catch (Throwable t) {
            // getName 是 boot image 里的热点方法，个别 ROM/ART 上 hook 失败不应影响启动。
            Log.w(TAG, "hook Class." + methodName + " failed", t);
        }
    }

    private static String spoof(Object receiver, Kind kind) {
        if (!(receiver instanceof Class)) {
            return null;
        }
        String real = PROXY_NAMES.get((Class<?>) receiver);
        if (real == null) {
            return null;
        }

        switch (kind) {
            case CANONICAL:
                return real.replace('$', '.');
            case SIMPLE: {
                int i = real.lastIndexOf('$');
                if (i < 0) {
                    i = real.lastIndexOf('.');
                }
                return i < 0 ? real : real.substring(i + 1);
            }
            case TO_STRING:
                return "class " + real;
            case TYPE_NAME:
            case NAME:
            default:
                return real;
        }
    }

    private enum Kind {
        NAME, TYPE_NAME, CANONICAL, SIMPLE, TO_STRING
    }
}