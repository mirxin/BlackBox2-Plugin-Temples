package com.example.plugin;

import android.util.Log;

import java.io.File;

/**
 * 加载模板自带的 native 库。
 *
 * <p>三个进程入口共用：native 库随 zip 下发，解包后位于
 * {@code <pluginDir>/lib/arm64-v8a/libexample.so}，只能 {@code System.load(绝对路径)}
 * （{@code loadLibrary} 要依赖宿主的 native lib 目录，拿不到）。</p>
 *
 * <p>JNI 符号必须与 C++ 一致：{@code Java_com_example_plugin_NativeBridge_native_1hello}。</p>
 */
final class NativeBridge {
    private static final String TAG = "ExamplePlugin";
    private static boolean loaded;

    private NativeBridge() {
    }

    static synchronized boolean load(File pluginDir) {
        if (loaded) {
            return true;
        }
        try {
            System.load(new File(pluginDir, "lib/arm64-v8a/libexample.so").getAbsolutePath());
            loaded = true;
            Log.i(TAG, "native loaded: " + native_hello());
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "Unable to load example native library", error);
            return false;
        }
    }

    static native String native_hello();
}
