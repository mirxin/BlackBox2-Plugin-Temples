package com.kirito.plugin;

import android.app.Application;
import android.util.Log;

import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginApi;
import xin.micro.blackbox.share.plugins.PluginEvent;

/**
 * Kirito 插件在虚拟应用进程里的入口。
 *
 * <p>本插件只关心虚拟应用的运行时（类名伪装、腾讯系 hook），所以 {@code boxplugin.json}
 * 只声明了 {@code clientEntryClass} —— 主进程与服务进程都不会加载它。</p>
 */
public final class Entry implements BlackBoxPlugin {
    private static final String TAG = "KiritoPlugin";

    @Override
    public boolean onLoad(PluginApi api) {
        try {
            java.io.File nativeLibrary =
                    new java.io.File(api.getPluginDir(), "lib/arm64-v8a/libkirito.so");
            System.load(nativeLibrary.getAbsolutePath());
            Log.i(TAG, "Kirito plugin loaded: " + native_hello());

            ClassNameCompat.install();
            // ObjectCompat.install();
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "Unable to load kirito native library", error);
            return false;
        }
    }

    @Override
    public void onEvent(PluginEvent event, Object... args) {
        if (event == PluginEvent.AFTER_APPLICATION_CREATE) {
            // args[2] 是访客 Application。插件加载器看不到访客 APK 的类，需要用它的
            // ClassLoader 去解析 com.tencent.mobileqq.*（类名被混淆时再走 DexKit 兜底）。
            Application application = args.length > 2 && args[2] instanceof Application
                    ? (Application) args[2]
                    : null;
            if (application == null) {
                return;
            }
            Log.i(TAG, "guest application ready: " + args[0] + " / " + args[1]);
        }
    }

    private static native String native_hello();
}
