package com.example.plugin;

import android.util.Log;

import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginApi;
import xin.micro.blackbox.share.plugins.PluginEvent;

/**
 * 服务进程（{@code ProcessType.Server}，即 {@code :black}）入口。
 *
 * <p>{@code :black} 承载全部 BlackBox binder 服务（AMS / PMS / …），也是唯一持有 native
 * link 注册表的地方。插件要参与系统服务代理、进程管理这类「宿主级」逻辑时才需要它。</p>
 */
public final class ServiceEntry implements BlackBoxPlugin {
    private static final String TAG = "ExamplePlugin";

    @Override
    public boolean onLoad(PluginApi api) {
        Log.i(TAG, "ServiceEntry.onLoad id=" + api.getPluginId()
                + " process=" + api.getProcessType());
        return true;
    }

    @Override
    public void onEvent(PluginEvent event, Object... args) {
        if (event == PluginEvent.ON_SERVICE_INIT) {
            Log.i(TAG, "ON_SERVICE_INIT " + (args.length > 0 ? args[0] : null));
        }
    }
}
