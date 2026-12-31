package com.example.plugin;

import android.app.Application;
import android.util.Log;

import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginApi;
import xin.micro.blackbox.share.plugins.PluginEvent;

/**
 * 虚拟应用进程（{@code ProcessType.BAppClient}）入口。
 *
 * <p>插件的绝大多数功能都在这里：能拿到访客的包名 / 进程名 / Application，可以 hook
 * 访客的类。模板只把事件打印出来。</p>
 */
public final class ClientEntry implements BlackBoxPlugin {
    private static final String TAG = "ExamplePlugin";

    @Override
    public boolean onLoad(PluginApi api) {
        Log.i(TAG, "ClientEntry.onLoad id=" + api.getPluginId()
                + " process=" + api.getProcessType()
                + " dir=" + api.getPluginDir());
        // native 库加载失败就放弃本插件：返回 false 宿主会安静跳过（不重试）
        return NativeBridge.load(api.getPluginDir());
    }

    @Override
    public void onEvent(PluginEvent event, Object... args) {
        switch (event) {
            case ON_CLIENT_INIT:
                // args[0] = ClientConfig
                Log.i(TAG, "ON_CLIENT_INIT args=" + args.length);
                break;
            case ON_CLIENT_BIND_APPLICATION:
                // args[0] = packageName, args[1] = processName
                Log.i(TAG, "ON_CLIENT_BIND_APPLICATION " + args[0] + " / " + args[1]);
                break;
            case BEFORE_APPLICATION_CREATE:
                // args[0] = packageName, args[1] = processName,
                // args[2] = 访客 ClassLoader, args[3] = 访客 ApplicationInfo
                Log.i(TAG, "BEFORE_APPLICATION_CREATE " + args[0] + " / " + args[1]);
                break;
            case AFTER_APPLICATION_CREATE:
                // args[0] = packageName, args[1] = processName, args[2] = 访客 Application
                Application guest = args.length > 2 && args[2] instanceof Application
                        ? (Application) args[2]
                        : null;
                Log.i(TAG, "AFTER_APPLICATION_CREATE " + args[0]
                        + " app=" + (guest == null ? "null" : guest.getClass().getName()));
                break;
            default:
                // 主进程 / 服务进程的事件不会派发到本入口
                break;
        }
    }
}
