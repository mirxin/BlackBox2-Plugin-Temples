package com.boxdebug;

import android.app.Application;
import android.util.Log;

import java.io.File;

import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginApi;
import xin.micro.blackbox.share.plugins.PluginEvent;

/**
 * boxdebug 插件入口。
 *
 * <p>模块在访客进程里创建全屏调试浮窗，并监听音量键：音量上键显示，音量下键隐藏。</p>
 */
public final class Entry implements BlackBoxPlugin {
    private static final String TAG = "BoxDebug";

    /** 插件安装目录，native 库和 dex 在这里，插件升级会被重建。 */
    private File pluginDir;
    /** 插件的持久化目录，插件升级不会清空，收藏和内存记录都落在这里。 */
    private File dataDir;

    @Override
    public boolean onLoad(PluginApi api) {
        this.pluginDir = api.getPluginDir();
        // getPluginDir() 在每次插件升级时会被整个删掉，收藏的类 / 方法不能放那儿。
        this.dataDir = api.getPluginDataDir();
        if (dataDir == null) {
            dataDir = pluginDir;
            Log.w(TAG, "getPluginDataDir() unavailable, falling back to plugin dir");
        }
        Log.i(TAG, "BoxDebug plugin loaded, lib=" + pluginDir + ", data=" + dataDir);
        return true;
    }

    @Override
    public void onEvent(PluginEvent event, Object... args) {
        if (event != PluginEvent.AFTER_APPLICATION_CREATE) {
            return;
        }
        // args[2] 是访客的 Application。浮窗和生命周期监听都挂在它上面，
        // 这样插件不需要依赖任何 Activity 类名，也不会被宿主进程干扰。
        Application application = args.length > 2 && args[2] instanceof Application
                ? (Application) args[2] : null;
        if (application == null) {
            Log.w(TAG, "AFTER_APPLICATION_CREATE without Application, skip");
            return;
        }
        // args[1] 是访客进程名，多进程应用靠它区分彼此。
        String packageName = args.length > 0 && args[0] instanceof String
                ? (String) args[0] : application.getPackageName();
        String processName = args.length > 1 && args[1] instanceof String
                ? (String) args[1] : packageName;
        DebugSession.install(application, pluginDir, dataDir, packageName, processName);
    }
}
