package com.blackbox.plugin.xposed;

import android.content.pm.ApplicationInfo;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.IXposedHookInitPackageResources;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.callbacks.XC_InitPackageResources;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import com.blackbox.plugin.xposed.config.XposedConfig;
import com.blackbox.plugin.xposed.hook.XposedHookEngine;
import com.blackbox.plugin.xposed.config.XposedConfigParser;
import com.blackbox.plugin.xposed.config.XposedModuleConfig;
import com.blackbox.plugin.xposed.loader.LoadedXposedModule;
import com.blackbox.plugin.xposed.loader.XposedFrameworkParentLoader;
import com.blackbox.plugin.xposed.loader.XposedModuleRegistry;

/**
 * Xposed 支持对外的唯一入口（由 {@code box-client} 调用）。
 *
 * <p>职责链条就是任务要求的三步：</p>
 * <ol>
 *   <li><b>加载配置</b> —— 读 {@code <virtual>/cache/xposed/config.json}
 *       （见 {@link XposedConfigParser}）；</li>
 *   <li><b>确认作用域</b> —— 用「访客包名 + 访客进程名」过滤出本进程该加载的模块
 *       （见 {@code XposedScope#matches}）；</li>
 *   <li><b>加载</b> —— 对每个命中的模块读 {@code cache/xposed/<id>.apk}，
 *       建 DexClassLoader、实例化入口、依次调 {@code initZygote} 与
 *       {@code handleLoadPackage}（见 {@link XposedModuleRegistry}）。</li>
 * </ol>
 *
 * <p><b>调用时机由 client 决定</b>：必须在 {@code VMCore.load()} 之后（LSPlant 在
 * {@code libvmcore.so} 的 {@code JNI_OnLoad} 里初始化），且要在访客
 * {@code Application} 创建之前 —— 否则模块的第一个 hook 会晚于目标类初始化，
 * 典型后果是 {@code static final} 常量已经被算好了，hook 不生效。</p>
 *
 * <p>本类<b>不允许抛出任何异常</b>：Xposed 是可选能力，配置写坏或某个模块写坏
 * 只应让那个模块失效，不能让访客进程起不来。</p>
 */
public final class XposedSupport {

    private static final String TAG = "XposedSupport";

    private static volatile XposedConfig config;

    private XposedSupport() {
    }

    /**
     * 读取配置（不加载模块）。幂等，重复调用返回缓存实例。
     */
    public static XposedConfig loadConfig() {
        XposedConfig config = XposedSupport.config;
        if (config == null) {
            config = XposedConfigParser.load();
            XposedSupport.config = config;
        }
        return config;
    }

    /** 丢弃缓存的配置，下次 {@link #install} 重新读盘。 */
    public static void invalidateConfig() {
        config = null;
    }

    /**
     * 为当前访客进程装载 Xposed 模块。重复调用安全（已装载的模块不会重复初始化）。
     *
     * @param guestPackageName 访客包名
     * @param guestProcessName 访客进程名
     * @param guestClassLoader 访客 APK 的类加载器，模块 hook 访客类时要用它
     * @param appInfo          访客 ApplicationInfo，可为 null
     * @return 本次新装载的模块 id 列表（可能为空）
     */
    public static synchronized List<String> install(String guestPackageName,
                                                   String guestProcessName,
                                                   ClassLoader guestClassLoader,
                                                   ApplicationInfo appInfo) {
        try {
            return installInternal(guestPackageName, guestProcessName, guestClassLoader, appInfo);
        } catch (Throwable t) {
            // 兜底：任何未预料的异常都不能影响访客启动
            XposedLog.e("unexpected failure while installing xposed modules", t);
            return Collections.emptyList();
        }
    }

    private static List<String> installInternal(String guestPackageName,
                                               String guestProcessName,
                                               ClassLoader guestClassLoader,
                                               ApplicationInfo appInfo) {
        XposedConfig config = loadConfig();
        if (!config.isEnabled()) {
            XposedLog.i(XposedLog.CONFIG + "总开关关闭（" + config.getSource() + "），不加载任何模块");
            return Collections.emptyList();
        }
        if (guestPackageName == null) {
            XposedLog.w(XposedLog.SCOPE + "访客包名为 null，跳过");
            return Collections.emptyList();
        }

        List<XposedModuleConfig> candidates = config.resolveFor(guestPackageName, guestProcessName);
        // 这一行是排查「模块没生效」的第二个关键点：作用域没命中时，
        // 模块根本不会进这个进程，日志也只有这一条。
        XposedLog.i(XposedLog.SCOPE + "进程 " + guestPackageName + '/' + guestProcessName
                + "：配置里共 " + config.getModules().size() + " 个模块，命中 "
                + candidates.size() + " 个");
        for (XposedModuleConfig all : config.getModules()) {
            XposedLog.d(XposedLog.SCOPE + "  - " + all.getId()
                    + " enabled=" + all.isEnabled()
                    + " scope=" + all.getScope()
                    + " -> " + (all.isEnabled()
                        && all.getScope().matches(guestPackageName, guestProcessName)
                        ? "命中" : "跳过"));
        }
        if (candidates.isEmpty()) {
            XposedLog.i(XposedLog.SCOPE + "没有模块命中本进程，Xposed 不生效");
            return Collections.emptyList();
        }

        List<String> installed = new ArrayList<>();
        if (!CheckJniSupport.isDisabled()) {
            // 没有 CheckJNI 的话模块的 native 代码不会被 ART 拦；一旦它还在开，
            // 模块里任何一条签名对不上的 JNI 调用都会把访客进程直接 abort（见
            // CheckJniSupport）。这里只警告一次，不阻止加载。
            XposedLog.w(XposedLog.LOADER + "本进程 CheckJNI 仍处于开启状态（libxposed.so "
                    + "未加载或关闭失败）：模块的 native 代码若有越界 JNI 调用会直接 abort "
                    + "整个访客进程，Java 侧 catch 不到");
        }
        for (XposedModuleConfig candidate : candidates) {
            // 已装载的模块不再重复初始化（表本身就做去重，这里只是提前短路）
            if (XposedModuleRegistry.find(candidate.getId()) != null) {
                continue;
            }
            if (installModule(candidate, guestPackageName, guestProcessName,
                    guestClassLoader, appInfo)) {
                installed.add(candidate.getId());
            }
        }
        if (!installed.isEmpty()) {
            XposedLog.i(XposedLog.SCOPE + "本进程已装载 " + installed.size()
                    + " 个模块：" + installed);
        } else {
            XposedLog.w(XposedLog.SCOPE + "命中 " + candidates.size()
                    + " 个模块但全部加载失败，见上面的 [loader] 日志");
        }
        return installed;
    }

    private static boolean installModule(XposedModuleConfig moduleConfig,
                                         String guestPackageName,
                                         String guestProcessName,
                                         ClassLoader guestClassLoader,
                                         ApplicationInfo appInfo) {
        String moduleId = moduleConfig.getId();
        File apk = XposedPaths.moduleApk(moduleConfig.getApkName());
        if (!apk.isFile()) {
            XposedLog.stage(moduleId, XposedLog.LOADER, "APK 缺失，期望路径 " + apk
                    + "（检查 config.json 的 \"apk\" 字段或 \"id\"）");
            return false;
        }

        LoadedXposedModule module = XposedModuleRegistry.load(
                moduleId, apk, guestPackageName, guestProcessName);
        if (module == null) {
            return false;
        }

        // 1) initZygote：本进程初始化，每个模块只调一次
        if (!module.isZygoteInitialized()) {
            module.markZygoteInitialized();
            IXposedHookZygoteInit.StartupParam startupParam =
                    new IXposedHookZygoteInit.StartupParam();
            startupParam.modulePath = apk.getAbsolutePath();
            startupParam.startsSystemServer = false;
            for (IXposedHookZygoteInit hook : module.getZygoteHooks()) {
                try {
                    hook.initZygote(startupParam);
                } catch (Throwable t) {
                    XposedLog.stageError(moduleId, XposedLog.LOADER,
                            "initZygote 抛异常（" + XposedLog.describe(t) + "）", t);
                }
            }
        }

        // 2) handleLoadPackage：带着作用域命中的包/进程信息
        XC_LoadPackage.LoadPackageParam lpparam = new XC_LoadPackage.LoadPackageParam();
        lpparam.packageName = guestPackageName;
        lpparam.processName = guestProcessName;
        lpparam.classLoader = guestClassLoader;
        lpparam.appInfo = appInfo;
        lpparam.isFirstApplication = guestPackageName.equals(guestProcessName);
        lpparam.moduleId = moduleId;
        int hookCountBefore = XposedHookEngine.hookedMethodCount();
        for (IXposedHookLoadPackage hook : module.getLoadPackageHooks()) {
            try {
                hook.handleLoadPackage(lpparam);
            } catch (Throwable t) {
                // 这是「模块装了但什么都不做」最常见的原因：入口里抛异常被吞掉
                XposedLog.stageError(moduleId, XposedLog.LOADER,
                        "handleLoadPackage 抛异常（" + XposedLog.describe(t) + "）", t);
            }
        }
        int hookCountAfter = XposedHookEngine.hookedMethodCount();
        int added = hookCountAfter - hookCountBefore;

        // 3) handleInitPackageResources：资源 hook 入口。
        //
        // 真实 Xposed 在 zygote 里换掉系统 Resources，所以能拿到非 null 的 resparam.res；
        // 本框架没有 zygote，res 恒为 null（见 XC_InitPackageResources 的注释）。
        // 这里仍然调用入口：很多模块把「创建自己的 XModuleResources」写在 initZygote 里，
        // 但也有模块在 handleInitPackageResources 里做别的初始化，调用它比不调用更接近
        // 真实行为；异常同样吞掉。
        for (IXposedHookInitPackageResources hook : module.getResourceHooks()) {
            XC_InitPackageResources.InitPackageResourcesParam resparam =
                    new XC_InitPackageResources.InitPackageResourcesParam();
            resparam.packageName = guestPackageName;
            resparam.res = null;
            try {
                hook.handleInitPackageResources(resparam);
            } catch (Throwable t) {
                XposedLog.stageError(moduleId, XposedLog.LOADER,
                        "handleInitPackageResources 抛异常（" + XposedLog.describe(t) + "）", t);
            }
        }

        // 「有没有真的挂上 hook」是排查的第三个关键点：模块能不报错地跑完
        // handleLoadPackage，但一个 hook 都没挂（通常是用到了 api82 里没有的方法/
        // 类，异常被上层 catch 掉了）。
        if (added > 0) {
            XposedLog.stage(moduleId, XposedLog.HOOK, "本次新增 hook 目标 "
                    + added + " 个，进程内累计 " + hookCountAfter + " 个");
        } else {
            // 明确标成警告：以前这里和正常加载一样是 I 级日志，看起来像成功了，
            // 实际上模块什么都没做（用户就是这样被误导的）。
            XposedLog.stage(moduleId, XposedLog.HOOK,
                    "本次新增 hook 目标 0 个 —— 模块没有挂上任何 hook，"
                            + "检查上面的 loader 日志里有没有异常");
            // 模块自己判断环境不合格时通常一声不响，唯一线索是它看到的类加载器链，
            // 所以这里无条件打一行，供对照模块日志里的 "Unsupported class loader"。
            XposedLog.stage(moduleId, XposedLog.LOADER,
                    "模块可见的类加载器链："
                            + XposedFrameworkParentLoader.describeChain(
                                    module.getClassLoader()));
        }

        if (added > 0) {
            XposedLog.stage(moduleId, XposedLog.LOADER, "加载完成 " + apk.getName()
                    + "（scope: " + moduleConfig.getScope() + "）");
        } else {
            XposedLog.stageError(moduleId, XposedLog.LOADER,
                    "已装载但未生效 " + apk.getName() + "：入口跑完了却没有注册任何 hook。"
                            + "最常见的原因是入口里的异常被它自己 catch 掉了，或它依赖的类"
                            + "因版本不匹配而链接失败（见上面的 NoSuchMethodError / "
                            + "NoClassDefFoundError）", null);
        }
        return true;
    }

    /** 本进程已装载的模块 id（调试 / UI 展示用）。 */
    public static Set<String> getInstalledModuleIds() {
        return XposedModuleRegistry.getLoadedModuleIds();
    }
}
