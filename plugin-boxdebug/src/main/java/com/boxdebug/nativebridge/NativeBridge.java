package com.boxdebug.nativebridge;

import android.util.Log;

import com.boxdebug.core.MemoryRegion;
import com.boxdebug.core.NativeCall;
import com.boxdebug.core.NativeHookInfo;
import com.boxdebug.core.SoModule;
import com.boxdebug.core.SoSymbol;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * libboxdebug.so 的 JNI 门面。
 *
 * <p>native 层返回的都是「一列用 | 拼好的字符串」，在这里解析成 Java 对象。
 * 用字符串而不是大量对象，是因为 native 侧要避免 JNI 对象分配，调用频率又很高。</p>
 */
public final class NativeBridge {

    private static final String TAG = "BoxDebugNative";
    private static final String LIBRARY = "libboxdebug.so";

    private static volatile boolean loaded;

    private NativeBridge() {
    }

    /** 在访问任何 native 方法之前调用。加载失败时所有 isAvailable() 都为 false。 */
    public static boolean load(File pluginDir) {
        if (loaded) {
            return true;
        }
        synchronized (NativeBridge.class) {
            if (loaded) {
                return true;
            }
            File library = pluginDir == null ? null : new File(pluginDir, "lib/arm64-v8a/" + LIBRARY);
            try {
                if (library != null && library.isFile()) {
                    System.load(library.getAbsolutePath());
                } else {
                    System.loadLibrary("boxdebug");
                }
                loaded = true;
                Log.i(TAG, "native library loaded");
            } catch (Throwable error) {
                Log.e(TAG, "unable to load native library", error);
            }
            return loaded;
        }
    }

    public static boolean isAvailable() {
        return loaded;
    }

    public static List<SoModule> modules() {
        List<SoModule> modules = new ArrayList<>();
        if (!loaded) {
            return modules;
        }
        String[] lines = nativeListModules();
        if (lines == null) {
            return modules;
        }
        for (String line : lines) {
            String[] parts = line.split("\\|", 4);
            if (parts.length < 4) {
                continue;
            }
            try {
                SoModule module = new SoModule();
                module.base = Long.parseUnsignedLong(parts[0], 16);
                module.size = Long.parseUnsignedLong(parts[1], 16);
                module.name = parts[2];
                module.path = parts[3];
                modules.add(module);
            } catch (NumberFormatException ignored) {
                // native 侧格式变化时直接跳过这一行，不要影响整个列表。
            }
        }
        return modules;
    }

    public static List<MemoryRegion> regions() {
        List<MemoryRegion> regions = new ArrayList<>();
        if (!loaded) {
            return regions;
        }
        String[] lines = nativeListRegions();
        if (lines == null) {
            return regions;
        }
        for (String line : lines) {
            String[] parts = line.split("\\|", 4);
            if (parts.length < 4) {
                continue;
            }
            try {
                MemoryRegion region = new MemoryRegion();
                region.start = Long.parseUnsignedLong(parts[0], 16);
                region.end = Long.parseUnsignedLong(parts[1], 16);
                String prot = parts[2];
                region.readable = prot.length() > 0 && prot.charAt(0) == 'r';
                region.writable = prot.length() > 1 && prot.charAt(1) == 'w';
                region.executable = prot.length() > 2 && prot.charAt(2) == 'x';
                region.path = parts[3];
                regions.add(region);
            } catch (NumberFormatException ignored) {
            }
        }
        return regions;
    }

    public static List<SoSymbol> symbols(SoModule module, int limit) {
        List<SoSymbol> symbols = new ArrayList<>();
        if (!loaded || module == null) {
            return symbols;
        }
        String[] lines = nativeListSymbols(module.base, module.path, limit);
        if (lines == null) {
            return symbols;
        }
        for (String line : lines) {
            String[] parts = line.split("\\|", 5);
            if (parts.length < 5) {
                continue;
            }
            try {
                SoSymbol symbol = new SoSymbol();
                symbol.address = Long.parseUnsignedLong(parts[0], 16);
                symbol.size = Long.parseUnsignedLong(parts[1], 16);
                symbol.bind = Integer.parseInt(parts[2]);
                symbol.type = Integer.parseInt(parts[3]);
                symbol.name = parts[4];
                symbols.add(symbol);
            } catch (NumberFormatException ignored) {
            }
        }
        return symbols;
    }

    public static long findSymbol(SoModule module, String name) {
        if (!loaded || module == null || name == null || name.isEmpty()) {
            return 0L;
        }
        return nativeFindSymbol(module.base, module.path, name);
    }

    public static int maxHooks() {
        return loaded ? nativeMaxHooks() : 0;
    }

    public static int hook(long target, String name, String module) {
        if (!loaded || target == 0) {
            return -1;
        }
        return nativeHook(target, name == null ? "" : name, module == null ? "" : module);
    }

    public static boolean unhook(int id) {
        return loaded && nativeUnhook(id);
    }

    public static List<NativeHookInfo> hooks() {
        List<NativeHookInfo> hooks = new ArrayList<>();
        if (!loaded) {
            return hooks;
        }
        String[] lines = nativeListHooks();
        if (lines == null) {
            return hooks;
        }
        for (String line : lines) {
            String[] parts = line.split("\\|", 5);
            if (parts.length < 5) {
                continue;
            }
            try {
                NativeHookInfo hook = new NativeHookInfo();
                hook.id = Integer.parseInt(parts[0]);
                hook.target = Long.parseUnsignedLong(parts[1], 16);
                hook.module = parts[2];
                hook.name = parts[3];
                hook.calls = Long.parseLong(parts[4]);
                hooks.add(hook);
            } catch (NumberFormatException ignored) {
            }
        }
        return hooks;
    }

    public static List<NativeCall> takeCalls(int max) {
        List<NativeCall> calls = new ArrayList<>();
        if (!loaded) {
            return calls;
        }
        String[] lines = nativeTakeCalls(max);
        if (lines == null) {
            return calls;
        }
        for (String line : lines) {
            String[] parts = line.split("\\|", 5);
            if (parts.length < 5) {
                continue;
            }
            try {
                NativeCall call = new NativeCall();
                call.hook = Integer.parseInt(parts[0]);
                call.timeMillis = Long.parseLong(parts[1]);
                call.tid = Long.parseLong(parts[2]);
                call.ret = Long.parseUnsignedLong(parts[3], 16);
                String[] args = parts[4].split(",");
                for (int i = 0; i < call.args.length && i < args.length; i++) {
                    call.args[i] = Long.parseUnsignedLong(args[i].trim(), 16);
                }
                calls.add(call);
            } catch (NumberFormatException ignored) {
            }
        }
        return calls;
    }

    public static void clearCalls() {
        if (loaded) {
            nativeClearCalls();
        }
    }

    public static long[] search(long start, long end, int type, byte[] pattern, double epsilon,
                                int limit) {
        if (!loaded || pattern == null || pattern.length == 0) {
            return new long[0];
        }
        long[] result = nativeSearch(start, end, type, pattern, epsilon, limit);
        return result == null ? new long[0] : result;
    }

    public static long[] filter(long[] addresses, int type, byte[] pattern, double epsilon) {
        if (!loaded || addresses == null || addresses.length == 0 || pattern == null) {
            return new long[0];
        }
        long[] result = nativeFilter(addresses, type, pattern, epsilon);
        return result == null ? new long[0] : result;
    }

    public static byte[] read(long address, int size) {
        return loaded ? nativeRead(address, size) : null;
    }

    public static boolean write(long address, byte[] data) {
        return loaded && nativeWrite(address, data);
    }

    public static String hexDump(long address, int size) {
        return loaded ? nativeHexDump(address, size) : "native 库未加载";
    }

    public static int protection(long address) {
        return loaded ? nativeProtection(address) : -1;
    }

    public static boolean matches(long address, int type, byte[] pattern, double epsilon) {
        return loaded && pattern != null && nativeMatches(address, type, pattern, epsilon);
    }

    private static native String[] nativeListModules();

    private static native String[] nativeListRegions();

    private static native String[] nativeListSymbols(long base, String path, int limit);

    private static native long nativeFindSymbol(long base, String path, String name);

    private static native int nativeMaxHooks();

    private static native int nativeHook(long target, String name, String module);

    private static native boolean nativeUnhook(int id);

    private static native String[] nativeListHooks();

    private static native String[] nativeTakeCalls(int max);

    private static native void nativeClearCalls();

    private static native long[] nativeSearch(long start, long end, int type, byte[] pattern,
                                              double epsilon, int limit);

    private static native long[] nativeFilter(long[] addresses, int type, byte[] pattern,
                                              double epsilon);

    private static native byte[] nativeRead(long address, int size);

    private static native boolean nativeWrite(long address, byte[] data);

    private static native String nativeHexDump(long address, int size);

    private static native int nativeProtection(long address);

    private static native boolean nativeMatches(long address, int type, byte[] pattern,
                                                double epsilon);
}
