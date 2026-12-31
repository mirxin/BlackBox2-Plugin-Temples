package com.kirito.plugin;

import android.util.Log;

import java.lang.reflect.Method;

import xin.micro.blackbox.lsplant.HookCallback;
import xin.micro.blackbox.lsplant.HookHandle;
import xin.micro.blackbox.lsplant.LSPlantHook;

public final class ObjectCompat {

    private static final String TAG = "ObjectCompat";

    private static volatile boolean installed;
    private static final ThreadLocal<Boolean> inHook = new ThreadLocal<>();

    private ObjectCompat() {
    }

    public static void install() {
        if (installed) {
            return;
        }
        installed = true;

        hookGetClass();
        hookToString();
    }

    private static void hookGetClass() {
        try {
            Method getClassMethod = Object.class.getDeclaredMethod("getClass");
            if (LSPlantHook.isHooked(getClassMethod)) {
                Log.d(TAG, "Object.getClass already hooked, skip");
                return;
            }
            LSPlantHook.hookMethod(getClassMethod, new HookCallback() {
                @Override
                public Object onHooked(HookHandle handle, Object receiver, Object[] args) throws Throwable {
                    if (Boolean.TRUE.equals(inHook.get())) {
                        return handle.invokeOriginal(receiver, args);
                    }
                    inHook.set(Boolean.TRUE);
                    try {
                        Object thisObj = receiver;
                        // 说明：旧实现此处判 `thisObj.getClass() == BinderProxy.class` 后返回
                        // BinderProxy.getBase() 的真实 Class。BinderProxy 已随动态代理体系整体
                        // 删除（所有服务改走 native binder 拦截，不再生成该类），故只剩原始逻辑。
                        return handle.invokeOriginal(thisObj, args);
                    } finally {
                        inHook.remove();
                    }
                }
            });
            Log.i(TAG, "hooked Object.getClass");
        } catch (Throwable t) {
            Log.w(TAG, "hook Object.getClass failed", t);
        }
    }

    private static void hookToString() {
        try {
            Method toStringMethod = Object.class.getDeclaredMethod("toString");
            if (LSPlantHook.isHooked(toStringMethod)) {
                Log.d(TAG, "Object.toString already hooked, skip");
                return;
            }
            LSPlantHook.hookMethod(toStringMethod, new HookCallback() {
                @Override
                public Object onHooked(HookHandle handle, Object receiver, Object[] args) throws Throwable {
                    if (Boolean.TRUE.equals(inHook.get())) {
                        return handle.invokeOriginal(receiver, args);
                    }
                    inHook.set(Boolean.TRUE);
                    try {
                        Object thisObj = receiver;
                        // 同上：BinderProxy 已删除，不再有需要剥离外壳的对象。
                        return handle.invokeOriginal(thisObj, args);
                    } finally {
                        inHook.remove();
                    }
                }
            });
            Log.i(TAG, "hooked Object.toString");
        } catch (Throwable t) {
            Log.w(TAG, "hook Object.toString failed", t);
        }
    }
}