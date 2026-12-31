package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 模块入口之一：在每个访客进程里、模块的 {@code handleLoadPackage} 之前调用一次。
 *
 * <p>真实 Xposed 只在 zygote 里跑一次 {@code initZygote}，本框架没有 zygote，
 * 因此这里的语义是「<b>本进程初始化</b>」：一个应用起 N 个进程就调用 N 次，
 * 每次只传当前进程的模块路径。{@code startsSystemServer} 恒为 false。</p>
 *
 * <p>适合放「与进程无关的类查找 / 常量初始化」；真正的按包分发逻辑请放到
 * {@link IXposedHookLoadPackage}。</p>
 */
public interface IXposedHookZygoteInit {

    void initZygote(StartupParam startupParam) throws Throwable;

    class StartupParam {
        /** 模块 APK 在虚拟树里的绝对路径。 */
        public String modulePath;
        /** 恒为 false：本框架没有 system_server 阶段。 */
        public boolean startsSystemServer;
    }
}
