package com.blackbox.plugin.xposed;

import xin.micro.blackbox.share.model.ProcessType;
import xin.micro.blackbox.share.plugins.BlackBoxPlugin;
import xin.micro.blackbox.share.plugins.PluginApi;

/**
 * Xposed 插件在<b>宿主主进程</b>的入口。
 *
 * <p>主进程是唯一有 UI 的进程，所以这里只做两件事：</p>
 * <ol>
 *   <li>把 {@link XposedPaths} 指向插件私有数据目录（与其它进程同一个路径，配置全局共享）；</li>
 *   <li>注册管理界面（{@link XposedUiPage}），宿主插件列表里会多出一个「进入」入口。</li>
 * </ol>
 *
 * <p>真正的模块装载发生在虚拟应用进程，见 {@code ClientEntry}。</p>
 */
public final class MainEntry implements BlackBoxPlugin {

    @Override
    public boolean onLoad(PluginApi api) {
        if (api.getProcessType() != ProcessType.Main) {
            // 宿主保证只实例化匹配的入口，这里只是防御
            return false;
        }
        XposedPaths.init(api.getPluginDataDir(), api.getVirtualRoot());
        // 管理界面直接复用运行期的配置解析 / 文件层（同一套规则，装得进就一定加载得起来）
        api.registerUi(new XposedUiPage(api.getHostContext()));
        return true;
    }

}
