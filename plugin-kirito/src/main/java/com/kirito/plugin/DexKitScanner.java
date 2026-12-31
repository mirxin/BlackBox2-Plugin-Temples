package com.kirito.plugin;

import android.app.Application;
import android.util.Log;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import xin.micro.blackbox.dexkit.DexKitCompat;

/**
 * DexKit bridge 和查询结果解析的通用工具。
 *
 * <p>此类负责缓存访客 APK 的 bridge、执行调用方提供的查询，并把结果解析为访客
 * class loader 中的反射方法。具体目标和候选选择策略由对应功能类负责。
 */
public final class DexKitScanner {

    private static final String TAG = "DexKitScanner";

    private static final Object BRIDGE_LOCK = new Object();

    /** 解析 APK 很贵，跨调用缓存一个 bridge；换 APK（多开/多进程）时才重建。 */
    private static DexKitBridge bridge;
    private static String bridgeApkPath;

    private DexKitScanner() {
    }

    /** 在访客 APK 中执行自定义方法查询，并解析访客类加载器中的候选方法。 */
    public static List<Method> findMethods(Application guestApplication, FindMethod query) {
        if (guestApplication == null || query == null) {
            return Collections.emptyList();
        }

        List<Method> methods = new ArrayList<>();
        ClassLoader guestClassLoader = guestApplication.getClassLoader();
        synchronized (BRIDGE_LOCK) {
            try {
                MethodDataList candidates = bridge(guestApplication).findMethod(query);
                if (candidates == null || candidates.isEmpty()) {
                    return methods;
                }
                for (MethodData candidate : candidates) {
                    try {
                        Method method = candidate.getMethodInstance(guestClassLoader);
                        if (method != null) {
                            methods.add(method);
                            Log.i(TAG, "resolved by DexKit: " + method);
                        }
                    } catch (Throwable error) {
                        Log.w(TAG, "resolve DexKit candidate failed: "
                                + candidate.getMethodSign(), error);
                    }
                }
            } catch (Throwable error) {
                Log.w(TAG, "DexKit lookup failed", error);
            }
        }
        return methods;
    }

    /** 释放缓存的 bridge；访客进程结束或插件停用时调用。 */
    public static void release() {
        synchronized (BRIDGE_LOCK) {
            DexKitCompat.closeQuietly(bridge);
            bridge = null;
            bridgeApkPath = null;
        }
    }

    private static DexKitBridge bridge(Application guestApplication) {
        synchronized (BRIDGE_LOCK) {
            String apkPath = guestApplication.getApplicationInfo() != null
                    ? guestApplication.getApplicationInfo().sourceDir
                    : null;
            if (bridge != null && bridge.isValid()
                    && apkPath != null && apkPath.equals(bridgeApkPath)) {
                return bridge;
            }
            DexKitCompat.closeQuietly(bridge);
            bridge = DexKitCompat.createForApplication(guestApplication);
            bridgeApkPath = apkPath;
            return bridge;
        }
    }
}
