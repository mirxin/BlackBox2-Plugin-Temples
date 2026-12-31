package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_InitPackageResources;

/**
 * 模块入口之一：资源初始化。
 *
 * <p><b>本框架会调用它，但 {@code resparam.res} 恒为 null。</b>真实 Xposed 在 zygote
 * 里把系统的 {@code Resources} 换成 {@code XResources}，所以这里能拿到一个可
 * {@code setReplacement(...)} 的对象；本框架没有 zygote 注入点（访客的
 * {@code Resources} 由它自己的 {@code LoadedApk} 创建，中途换掉会让访客读资源全面
 * 失效），做不到这一步。</p>
 *
 * <p>因此这个入口能做的事：</p>
 * <ul>
 *   <li><b>能</b>：创建自己的 {@code XModuleResources}（读模块 APK 里的资源）、
 *       做与资源无关的初始化；</li>
 *   <li><b>不能</b>：{@code resparam.res.setReplacement(...)} —— {@code res} 是 null，
 *       会 NPE。要替换访客应用的资源，本框架不支持。</li>
 * </ul>
 *
 * <p>加载时会打一条警告说明这一点，避免模块作者误判成 hook 没生效。</p>
 */
public interface IXposedHookInitPackageResources {
    void handleInitPackageResources(XC_InitPackageResources.InitPackageResourcesParam resparam)
            throws Throwable;
}
