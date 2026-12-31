package com.boxdebug.core;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.boxdebug.nativebridge.NativeBridge;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内存搜索会话。
 *
 * <p>第一轮在整个可读（或可写）区间里扫描，之后每一轮在上一次的结果里筛。
 * 扫描很慢，全部放在单线程后台执行，结果通过主线程回调交回界面。</p>
 */
public final class MemorySearch {

    private static final String TAG = "BoxDebugMemory";

    public static final int DEFAULT_LIMIT = 5000;

    public interface Callback {
        /**
         * @param addresses 命中地址（升序）
         * @param message   给用户看的一句话结果说明
         */
        void onResult(long[] addresses, String message);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "boxdebug-memory");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    private ValueType type = ValueType.DWORD;
    private double epsilon;
    private long[] results = new long[0];

    public ValueType getType() {
        return type;
    }

    public double getEpsilon() {
        return epsilon;
    }

    public long[] getResults() {
        return results;
    }

    public boolean isRunning() {
        return running.get();
    }

    public void cancel() {
        cancelled.set(true);
    }

    public void reset() {
        results = new long[0];
    }

    /**
     * 第一轮搜索：遍历所有符合条件的映射。
     *
     * @param writableOnly true 时只扫可写映射（改值场景下更快更准）
     */
    public void search(ValueType valueType, byte[] pattern, double eps, boolean writableOnly,
                       Callback callback) {
        if (!NativeBridge.isAvailable() || pattern == null || pattern.length == 0) {
            post(callback, new long[0], "native 库不可用或输入无效");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            post(callback, results, "正在搜索，请稍候");
            return;
        }
        cancelled.set(false);
        type = valueType;
        epsilon = eps;
        final int typeCode = valueType.code;
        executor.execute(() -> {
            long startTime = System.currentTimeMillis();
            List<Long> found = new ArrayList<>();
            String[] message = new String[1];
            try {
                int scanned = 0;
                for (MemoryRegion region : NativeBridge.regions()) {
                    if (cancelled.get()) {
                        break;
                    }
                    if (!region.readable || (writableOnly && !region.writable)) {
                        continue;
                    }
                    // 跳过超大匿名保护区之外的东西没有意义，但要防地址越界。
                    if (region.end <= region.start) {
                        continue;
                    }
                    long[] hit = NativeBridge.search(region.start, region.end, typeCode, pattern,
                            eps, DEFAULT_LIMIT - found.size());
                    if (hit.length > 0) {
                        for (long address : hit) {
                            found.add(address);
                        }
                    }
                    scanned++;
                    if (found.size() >= DEFAULT_LIMIT) {
                        break;
                    }
                }
                long elapsed = System.currentTimeMillis() - startTime;
                message[0] = "扫描 " + scanned + " 个区间，命中 " + found.size()
                        + " 处，耗时 " + elapsed + " ms"
                        + (found.size() >= DEFAULT_LIMIT ? "（已达上限）" : "");
            } catch (Throwable error) {
                Log.w(TAG, "memory search failed", error);
                message[0] = "搜索失败: " + error;
            }
            long[] addresses = toArray(found);
            final String text = message[0];
            mainHandler.post(() -> {
                results = addresses;
                running.set(false);
                if (callback != null) {
                    callback.onResult(addresses, text);
                }
            });
        });
    }

    /** 后续轮：在上一次结果里筛出仍然匹配的地址。 */
    public void filter(byte[] pattern, double eps, Callback callback) {
        if (!NativeBridge.isAvailable() || pattern == null || pattern.length == 0) {
            post(callback, results, "输入无效");
            return;
        }
        if (results.length == 0) {
            post(callback, results, "没有可筛选的结果，请先搜索");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            post(callback, results, "正在筛选，请稍候");
            return;
        }
        epsilon = eps;
        final long[] input = results;
        final int typeCode = type.code;
        executor.execute(() -> {
            long[] filtered = NativeBridge.filter(input, typeCode, pattern, eps);
            mainHandler.post(() -> {
                results = filtered;
                running.set(false);
                if (callback != null) {
                    callback.onResult(filtered, "筛选后剩余 " + filtered.length + " 处");
                }
            });
        });
    }

    /** 直接读一个地址的原始字节。 */
    public byte[] read(long address, int size) {
        return NativeBridge.read(address, size);
    }

    private void post(Callback callback, long[] addresses, String message) {
        mainHandler.post(() -> {
            if (callback != null) {
                callback.onResult(addresses, message);
            }
        });
    }

    private static long[] toArray(List<Long> values) {
        long[] array = new long[values.size()];
        for (int i = 0; i < values.size(); i++) {
            array[i] = values.get(i);
        }
        return array;
    }
}
