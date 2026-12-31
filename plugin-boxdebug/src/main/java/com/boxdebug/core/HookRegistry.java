package com.boxdebug.core;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import xin.micro.blackbox.lsplant.HookCallback;
import xin.micro.blackbox.lsplant.HookHandle;
import xin.micro.blackbox.lsplant.LSPlantHook;

/**
 * 当前进程内的 Hook 注册表，同时负责把调用记录投递到主线程。
 *
 * <p>Hook 出来的方法会被写进 {@link Storage} 的「自动 Hook」列表，下次启动、本进程被选成调试
 * 目标时由 {@link #restoreStoredHooks()} 重新挂上——Hook 本身没法跨进程存活，但「要 Hook 谁」
 * 可以。</p>
 */
public final class HookRegistry {

    private static final String TAG = "BoxDebugHooks";

    public interface Listener {
        void onHooksChanged();

        void onCallAdded(HookRecord record);
    }

    /** 批量恢复 Hook 的进度回调。总在主线程。 */
    public interface RestoreCallback {
        void onRestored(int restored, int failed);
    }

    private final Application application;
    private final Storage storage;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, HookRecord> hooks = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    public HookRegistry(Application application, Storage storage) {
        this.application = application;
        this.storage = storage;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized List<HookRecord> getHooks() {
        return new ArrayList<>(hooks.values());
    }

    public synchronized HookRecord getHook(String key) {
        return hooks.get(key);
    }

    public synchronized boolean isHooked(String key) {
        return hooks.containsKey(key);
    }

    public synchronized HookRecord hook(MethodData methodData) throws Throwable {
        if (methodData == null) {
            throw new IllegalArgumentException("methodData == null");
        }
        if (methodData.isStaticInitializer()) {
            throw new IllegalArgumentException("<clinit> 不支持 Hook");
        }
        String key = methodData.getDescriptor();
        HookRecord existing = hooks.get(key);
        if (existing != null) {
            return existing;
        }

        ClassLoader classLoader = application.getClassLoader();
        Member target;
        if (methodData.isConstructor()) {
            target = methodData.getConstructorInstance(classLoader);
        } else {
            target = methodData.getMethodInstance(classLoader);
        }

        HookRecord record = new HookRecord(methodData);
        HookCallback callback = (handle, receiver, args) -> {
            try {
                record.addCall(args);
                notifyCallAdded(record);
            } catch (Throwable error) {
                Log.w(TAG, "unable to record call for " + record.displayName(), error);
            }
            return handle.invokeOriginal(receiver, args);
        };

        HookHandle handle;
        if (target instanceof Constructor) {
            handle = LSPlantHook.hookConstructor((Constructor<?>) target, callback);
        } else if (target instanceof Method) {
            handle = LSPlantHook.hookMethod((Method) target, callback);
        } else {
            throw new IllegalStateException("不支持的目标: " + target);
        }
        record.setHandle(handle);
        hooks.put(key, record);
        // 记下来，下次启动自动恢复。
        storage.setAutoHook(methodData, true);
        notifyHooksChanged();
        return record;
    }

    public synchronized boolean unhook(String key) {
        HookRecord record = hooks.remove(key);
        if (record == null) {
            return false;
        }
        try {
            HookHandle handle = record.getHandle();
            if (handle != null) {
                handle.unhook();
            }
        } catch (Throwable error) {
            Log.w(TAG, "unhook failed: " + key, error);
        }
        // 用户主动取消，就别在下次启动又给他挂回来。
        storage.setAutoHook(key, false);
        notifyHooksChanged();
        return true;
    }

    public void clearCalls() {
        List<HookRecord> records;
        synchronized (this) {
            records = new ArrayList<>(hooks.values());
        }
        for (HookRecord record : records) {
            record.clearCalls();
        }
        notifyHooksChanged();
    }

    /**
     * 卸掉本进程所有 Hook，但保留 Storage 里「要自动 Hook」的记录。
     *
     * <p>用在调试目标切到别的进程时：旧进程已经把浮窗交出去了，继续替每个方法调用做记录只是白烧
     * CPU。等它重新被选成目标时 {@link #restoreStoredHooks} 会按记录挂回来。</p>
     */
    public void suspendAll() {
        List<HookRecord> records;
        synchronized (this) {
            if (hooks.isEmpty()) {
                return;
            }
            records = new ArrayList<>(hooks.values());
            hooks.clear();
        }
        for (HookRecord record : records) {
            try {
                HookHandle handle = record.getHandle();
                if (handle != null) {
                    handle.unhook();
                }
            } catch (Throwable error) {
                Log.w(TAG, "suspend hook failed: " + record.key, error);
            }
        }
        notifyHooksChanged();
    }

    /**
     * 把 Storage 里记着的「自动 Hook」方法全部恢复到这个进程。
     *
     * <p>顺序很重要：先 {@link ClassSearch#findMethod} 从 dex 里找回 {@link MethodData}，
     * 再真正挂 Hook。失败的（类被混淆改名、方法被删）只记日志，不影响其他方法。</p>
     */
    public void restoreStoredHooks(ClassSearch classSearch, RestoreCallback callback) {
        List<StoredMethod> stored = storage.getAutoHookMethods();
        if (stored.isEmpty()) {
            if (callback != null) {
                callback.onRestored(0, 0);
            }
            return;
        }
        RestoreJob job = new RestoreJob(stored, callback);
        job.next(classSearch);
    }

    /** 串行恢复：ClassSearch 内部是单线程的，一次性塞进去反而更难读日志。 */
    private final class RestoreJob {

        private final List<StoredMethod> pending;
        private final RestoreCallback callback;
        private int index;
        private int restored;
        private int failed;

        RestoreJob(List<StoredMethod> pending, RestoreCallback callback) {
            this.pending = pending;
            this.callback = callback;
        }

        void next(ClassSearch classSearch) {
            while (index < pending.size()) {
                StoredMethod stored = pending.get(index);
                boolean alreadyHooked;
                synchronized (HookRegistry.this) {
                    alreadyHooked = hooks.containsKey(stored.descriptor);
                }
                if (alreadyHooked) {
                    // 已经 Hook 过了（用户刚点的），跳过。
                    index++;
                    restored++;
                    continue;
                }
                classSearch.findMethod(stored.className, stored.descriptor,
                        (methodData, error) -> {
                            if (methodData == null) {
                                failed++;
                                Log.w(TAG, "无法恢复 " + stored.displayName() + ": " + error);
                            } else {
                                try {
                                    hook(methodData);
                                    restored++;
                                } catch (Throwable hookError) {
                                    failed++;
                                    Log.w(TAG, "恢复 Hook 失败 " + stored.displayName(),
                                            hookError);
                                }
                            }
                            index++;
                            next(classSearch);
                        });
                return;
            }
            if (callback != null) {
                int restoredCount = restored;
                int failedCount = failed;
                mainHandler.post(() -> callback.onRestored(restoredCount, failedCount));
            }
        }
    }

    private void notifyHooksChanged() {
        mainHandler.post(() -> {
            for (Listener listener : listeners) {
                try {
                    listener.onHooksChanged();
                } catch (Throwable error) {
                    Log.w(TAG, "hook listener failed", error);
                }
            }
        });
    }

    private void notifyCallAdded(HookRecord record) {
        mainHandler.post(() -> {
            for (Listener listener : listeners) {
                try {
                    listener.onCallAdded(record);
                } catch (Throwable error) {
                    Log.w(TAG, "call listener failed", error);
                }
            }
        });
    }
}
