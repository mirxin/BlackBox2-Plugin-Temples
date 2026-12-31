package com.blackbox.plugin.xposed;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import xin.micro.blackbox.share.model.ProcessType;
import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginApi;
import xin.micro.blackbox.share.plugins.PluginEvent;

/**
 * Xposed 插件在<b>虚拟应用进程</b>的入口（{@code ProcessType.BAppClient}）。
 *
 * <p>这是老版本 {@code BClient.handleBindApplication} 里那段
 * {@code XposedSupport.install(...)} 的等价物，只是搬到了插件里：宿主不再认识
 * Xposed，只在 {@link PluginEvent#BEFORE_APPLICATION_CREATE} 里把访客的
 * ClassLoader / ApplicationInfo 交出来，由本插件决定怎么用。</p>
 *
 * <p><b>时机要求</b>：必须在访客 {@code Application} 创建之前执行（宿主保证），
 * 且 LSPlant 已由宿主在 {@code VMCore.load()} 里初始化完毕 —— 那个调用在
 * {@code ClientMain.init()}，早于任何 {@code bindApplication}。</p>
 */
public final class ClientEntry implements BlackBoxPlugin {
    private static final String TAG = "XposedPlugin";

    @Override
    public boolean onLoad(PluginApi api) {
        if (api.getProcessType() != ProcessType.BAppClient) {
            return false;
        }
        XposedPaths.init(api.getPluginDataDir(), api.getVirtualRoot());
        // 必须在任何模块入口跑起来之前关掉 CheckJNI：模块的 native 代码普遍不是
        // CheckJNI-clean 的（VHax 的 CallVoidMethod(initCause) 就会让 ART 在进入 Java
        // 之前 abort 整个访客进程，Java 侧 catch 不到）。详见 CheckJniSupport。
        CheckJniSupport.disable(api.getPluginDir());
        return true;
    }

    @Override
    public void onEvent(PluginEvent event, Object... args) {
        if (event == PluginEvent.AFTER_APPLICATION_CREATE) {
            // 访客 Application 就绪：交给 AndroidAppHelper，模块通过
            // android.app.AndroidAppHelper.currentApplication() 就能拿到。
            // 官方 Xposed 是从 ActivityThread.mInitialApplication 反射取的，
            // 本框架是虚拟化环境、那个字段指向宿主，只能由宿主在事件里给。
            if (args.length > 2 && args[2] instanceof Application) {
                android.app.AndroidAppHelper.setCurrentApplication((Application) args[2]);
            }
            return;
        }
        if (event != PluginEvent.BEFORE_APPLICATION_CREATE) {
            return;
        }
        // 参数约定见 PluginEvent.BEFORE_APPLICATION_CREATE
        String packageName = args.length > 0 && args[0] instanceof String ? (String) args[0] : null;
        String processName = args.length > 1 && args[1] instanceof String ? (String) args[1] : packageName;
        ClassLoader guestClassLoader =
                args.length > 2 && args[2] instanceof ClassLoader ? (ClassLoader) args[2] : null;
        ApplicationInfo appInfo = args.length > 3 && args[3] instanceof ApplicationInfo
                ? (ApplicationInfo) args[3] : null;
        if (packageName == null) {
            Log.w(TAG, "BEFORE_APPLICATION_CREATE without package name, skip");
            return;
        }
        try {
            XposedSupport.install(packageName, processName, guestClassLoader, appInfo);
        } catch (Throwable e) {
            // Xposed 是可选能力：任何失败都只记日志，不能让访客启动失败
            Log.e(TAG, "xposed install failed for " + packageName, e);
        }
    }
}
