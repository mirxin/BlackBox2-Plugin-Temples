package com.boxdebug.core;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.boxdebug.nativebridge.NativeBridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native 空间的会话状态：so 列表、符号缓存、native hook 与调用记录。
 *
 * <p>native 侧的调用记录是环形缓冲区，这里用一个固定周期把它抽到 Java 侧，
 * 只在有人监听时轮询，切走 Native 空间后自动停下。</p>
 */
public final class NativeDebug {

    private static final String TAG = "BoxDebugNativeSpace";
    private static final int POLL_INTERVAL_MS = 400;
    private static final int MAX_CALLS_PER_HOOK = 200;
    private static final int TAKE_BATCH = 64;

    public interface Listener {
        void onHooksChanged();

        default void onCallsAdded() {
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "boxdebug-native");
        thread.setDaemon(true);
        return thread;
    });
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<Integer, List<NativeCall>> calls = new HashMap<>();
    private final Map<String, List<SoSymbol>> symbolCache = new HashMap<>();

    private List<SoModule> modules = new ArrayList<>();
    private final Runnable pollRunnable = this::pollCalls;
    private boolean polling;

    public boolean isAvailable() {
        return NativeBridge.isAvailable();
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
        startPolling();
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
        if (listeners.isEmpty()) {
            stopPolling();
        }
    }

    /** 重新读 /proc/self/maps。回调在主线程。 */
    public void refreshModules(Callback<List<SoModule>> callback) {
        executor.execute(() -> {
            List<SoModule> loaded = NativeBridge.modules();
            mainHandler.post(() -> {
                modules = loaded;
                if (callback != null) {
                    callback.onResult(loaded);
                }
            });
        });
    }

    public List<SoModule> getModules() {
        return modules;
    }

    /** 读符号表。命中缓存时直接回调（仍在主线程）。 */
    public void loadSymbols(SoModule module, Callback<List<SoSymbol>> callback) {
        if (module == null) {
            if (callback != null) {
                callback.onResult(new ArrayList<>());
            }
            return;
        }
        String key = module.path + "@" + Long.toHexString(module.base);
        List<SoSymbol> cached = symbolCache.get(key);
        if (cached != null) {
            if (callback != null) {
                callback.onResult(cached);
            }
            return;
        }
        executor.execute(() -> {
            List<SoSymbol> symbols = NativeBridge.symbols(module, 20000);
            mainHandler.post(() -> {
                symbolCache.put(key, symbols);
                if (callback != null) {
                    callback.onResult(symbols);
                }
            });
        });
    }

    public void clearSymbolCache() {
        symbolCache.clear();
    }

    public int hook(long target, String name, String module) {
        int id = NativeBridge.hook(target, name, module);
        if (id >= 0) {
            notifyHooksChanged();
        }
        return id;
    }

    public void unhook(int id) {
        if (NativeBridge.unhook(id)) {
            synchronized (calls) {
                calls.remove(id);
            }
            notifyHooksChanged();
        }
    }

    public List<NativeHookInfo> getHooks() {
        return NativeBridge.hooks();
    }

    public boolean isHooked(long target) {
        for (NativeHookInfo hook : NativeBridge.hooks()) {
            if (hook.target == target) {
                return true;
            }
        }
        return false;
    }

    public List<NativeCall> getCalls(int hookId) {
        synchronized (calls) {
            List<NativeCall> list = calls.get(hookId);
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        }
    }

    public void clearCalls() {
        synchronized (calls) {
            calls.clear();
        }
        NativeBridge.clearCalls();
        for (Listener listener : listeners) {
            safe(() -> listener.onCallsAdded());
        }
    }

    private void startPolling() {
        if (polling) {
            return;
        }
        polling = true;
        mainHandler.postDelayed(pollRunnable, POLL_INTERVAL_MS);
    }

    private void stopPolling() {
        polling = false;
        mainHandler.removeCallbacks(pollRunnable);
    }

    private void pollCalls() {
        polling = false;
        if (listeners.isEmpty() || !NativeBridge.isAvailable()) {
            return;
        }
        boolean added = false;
        try {
            while (true) {
                List<NativeCall> batch = NativeBridge.takeCalls(TAKE_BATCH);
                if (batch.isEmpty()) {
                    break;
                }
                synchronized (calls) {
                    for (NativeCall call : batch) {
                        List<NativeCall> list = calls.get(call.hook);
                        if (list == null) {
                            list = new ArrayList<>();
                            calls.put(call.hook, list);
                        }
                        list.add(0, call);
                        while (list.size() > MAX_CALLS_PER_HOOK) {
                            list.remove(list.size() - 1);
                        }
                    }
                }
                added = true;
                if (batch.size() < TAKE_BATCH) {
                    break;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "take native calls failed", error);
        }
        if (added) {
            for (Listener listener : listeners) {
                safe(listener::onCallsAdded);
            }
        }
        startPolling();
    }

    private void notifyHooksChanged() {
        for (Listener listener : listeners) {
            safe(listener::onHooksChanged);
        }
    }

    private static void safe(Runnable runnable) {
        try {
            runnable.run();
        } catch (Throwable error) {
            Log.w(TAG, "listener failed", error);
        }
    }

    public interface Callback<T> {
        void onResult(T value);
    }
}
