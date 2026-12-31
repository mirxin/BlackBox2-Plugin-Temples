package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 模块入口之一：每次有满足作用域的访客应用加载时调用。
 *
 * <p>与真实 Xposed 的差别：真实 Xposed 只在 zygote 阶段下发一次
 * {@code handleLoadPackage}，本框架没有 zygote，改为<b>在每个访客进程的
 * Application 创建之前</b>调用 —— 也就是说一个应用起 N 个进程就会收到 N 次，
 * 且每次的 {@code lpparam.processName} 不同。</p>
 */
public interface IXposedHookLoadPackage {
    void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable;
}
