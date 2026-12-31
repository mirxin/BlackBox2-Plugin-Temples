package com.example.plugin;

import android.util.Log;

import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginHost;
import xin.micro.blackbox.share.plugins.PluginApi;
import xin.micro.blackbox.share.plugins.PluginEvent;
import xin.micro.blackbox.share.plugins.PluginUiPage;

/**
 * 宿主主进程（{@code ProcessType.Main}）入口。
 *
 * <p>主进程是唯一有 UI 的进程：插件的设置页、列表页都挂在这里。模板注册了一个只显示
 * 一行文字的页面（见 {@link DemoUiPage}），在宿主的插件管理页里点击条目即可打开。</p>
 *
 * <p>主进程<b>没有</b>访客 Application，不要指望在这里拿到访客的类。</p>
 */
public final class MainEntry implements BlackBoxPlugin {
    private static final String TAG = "ExamplePlugin";

    @Override
    public boolean onLoad(PluginApi api) {
        Log.i(TAG, "MainEntry.onLoad id=" + api.getPluginId()
                + " dataDir=" + api.getPluginDataDir());
        boolean registered = api.registerUi(new DemoUiPage(api));
        Log.i(TAG, "registerUi -> " + registered);
        return true;
    }

    @Override
    public void onEvent(PluginEvent event, Object... args) {
        if (event == PluginEvent.ON_MAIN_PROCESS_INIT) {
            Log.i(TAG, "ON_MAIN_PROCESS_INIT " + (args.length > 0 ? args[0] : null));
        }
    }

    /** 示例界面：只放一段说明文字，演示「插件纯代码构建 UI」这条链路。 */
    private static final class DemoUiPage implements PluginUiPage {
        private final PluginApi api;
        private xin.micro.blackbox.share.plugins.PluginHost host;

        DemoUiPage(PluginApi api) {
            this.api = api;
        }

        @Override
        public void onAttachHost(xin.micro.blackbox.share.plugins.PluginHost host) {
            this.host = host;
        }

        @Override
        public CharSequence getTitle(android.content.Context context) {
            return "Example";
        }

        @Override
        public android.view.View createView(android.app.Activity activity) {
            int padding = (int) (activity.getResources().getDisplayMetrics().density * 24);

            android.widget.LinearLayout root = new android.widget.LinearLayout(activity);
            root.setOrientation(android.widget.LinearLayout.VERTICAL);
            root.setPadding(padding, padding, padding, padding);

            android.widget.TextView text = new android.widget.TextView(activity);
            text.setText("这是插件注册的界面。\n\n"
                    + "plugin id: " + api.getPluginId() + "\n"
                    + "process: " + api.getProcessType() + "\n"
                    + "data dir: " + api.getPluginDataDir() + "\n\n"
                    + "插件可以直接操作宿主 Context、读写自己的数据目录；"
                    + "需要选文件或弹 Toast 时用 PluginHost（在 onAttachHost 里拿到）。");
            root.addView(text);

            android.widget.Button button = new android.widget.Button(activity);
            button.setText("用 PluginHost 选一个文件");
            button.setOnClickListener(new android.view.View.OnClickListener() {
                @Override
                public void onClick(android.view.View v) {
                    if (host == null) {
                        return;
                    }
                    host.pickFile("*/*", new PluginHost.FilePickCallback() {
                        @Override
                        public void onPicked(android.net.Uri uri) {
                            host.toast(uri == null ? "已取消" : "选中：" + uri);
                        }
                    });
                }
            });
            root.addView(button);
            return root;
        }
    }
}
