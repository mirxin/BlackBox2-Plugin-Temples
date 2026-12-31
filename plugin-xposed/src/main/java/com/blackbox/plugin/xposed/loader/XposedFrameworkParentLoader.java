package com.blackbox.plugin.xposed.loader;

import java.util.ArrayList;
import java.util.List;

/**
 * 模块类加载器的父加载器：只放行「框架 API」与 boot classpath，宿主 APK 的类一概不可见。
 *
 * <h3>为什么需要它</h3>
 * <p>模块的加载器必须是<b>标准的</b>{@code dalvik.system.DexClassLoader} —— 大量模块
 * （尤其是带 native 的反作弊/加固模块）会通过
 * {@code getClass().getClassLoader().getClass().getName()} 判断自己是不是被塞进了
 * 私有加载器，一旦认不出来就拒绝注册 native，表现为「加载成功、hook 数为 0」。
 * 老实现用一个{@code XposedModuleClassLoader} 子类来做「模块类子优先」，模块能看到
 * 这个类名，日志里就是：</p>
 * <pre>
 *   Unsupported class loader: java.lang.Class&lt;com.blackbox.plugin.xposed.loader.XposedModuleClassLoader&gt;
 * </pre>
 *
 * <h3>子优先是怎么做到的</h3>
 * <p>不靠重写 {@code loadClass}，靠<b>收紧父加载器</b>：{@code DexClassLoader} 的
 * {@code loadClass} 先问父、再问自己的 dex。父加载器只认框架前缀，其余一律
 * {@code ClassNotFoundException}，于是每个类都会落到模块自己的 dex 上 —— 效果就是
 * 「模块自己的类优先」，而且不需要任何子类。</p>
 *
 * <p>同时宿主 APK 的类对模块<b>完全不可见</b>。这不是副作用而是修正：宿主里有被 R8
 * 改过名的 {@code kotlin.jvm.internal.Intrinsics}，模块自带一份官方版；在真实 Xposed
 * 里模块的父加载器是 BootClassLoader，本来就看不到宿主，所以不会互相遮蔽。老实现
 * 之所以要写子优先，就是在给「父加载器是宿主」这个错误前提打补丁。</p>
 *
 * <h3>放行的范围</h3>
 * <ul>
 *   <li>{@code de.robv.android.xposed.} —— 模块 API，必须用框架这一份，否则
 *       {@code hookMethod} 会记到模块自带的 {@code XposedBridge} 静态表里，框架看不到；</li>
 *   <li>{@code xin.micro.blackbox.} —— 宿主框架自身（插件 ABI、lsplant 等）；</li>
 *   <li>{@code com.blackbox.plugin.xposed.} —— 本插件；</li>
 *   <li>{@code org.apache.http.} —— API 28 起已从 boot classpath 移除，宿主通过
 *       「共享库」把它注回来了，模块沿用老写法时还能解析到；</li>
 *   <li>其余全部交给 {@link #getParent()}，也就是 BootClassLoader：{@code java.*}、
 *       {@code android.*}、{@code org.json.*}、{@code javax.*} 都在那里。</li>
 * </ul>
 *
 * <p>结论：模块能看到的类 = boot classpath + 框架 API + 自己的 dex，与真实 Xposed 一致。
 * 模块若依赖宿主 APK 里打包的第三方库（okhttp / gson …），必须把它们打进自己的 APK ——
 * 这也是 Xposed 模块的常规做法。</p>
 */
public final class XposedFrameworkParentLoader extends ClassLoader {

    /** 由宿主／框架提供的包前缀，只有这些会转给宿主加载器。 */
    private static final String[] FRAMEWORK_PREFIXES = {
            "de.robv.android.xposed.",
            "xin.micro.blackbox.",
            "com.blackbox.plugin.xposed.",
            "org.apache.http.",
            // Xposed 提供的「android.* 包里的框架类」。它们不是 Android 的一部分
            // （boot classpath 里没有），模块却按 android.* 全限定名引用，所以必须
            // 显式放行，否则模块一 import 就是 NoClassDefFoundError。
            //
            // 真机踩到：VHax 的 handleLoadPackage 第一行就引用
            // android.content.res.XModuleResources，整个入口直接失败、一个 hook
            // 都挂不上。只放行到具体类，不要放行整个 android.content.res ——
            // 那个包里全是真正的 framework 类，必须由 BootClassLoader 提供。
            "android.content.res.XModuleResources",
            "android.content.res.XResources",
            "android.content.res.XResForwarder",
            "android.app.AndroidAppHelper",
    };

    private final ClassLoader frameworkLoader;

    /**
     * @param frameworkLoader 提供框架类的加载器（宿主 APK 的 PathClassLoader）
     */
    XposedFrameworkParentLoader(ClassLoader frameworkLoader) {
        // 父加载器取 BootClassLoader：java./android. 等由它兜底，宿主 APK 不参与
        super(bootClassLoader());
        this.frameworkLoader = frameworkLoader;
    }

    private static ClassLoader bootClassLoader() {
        ClassLoader system = ClassLoader.getSystemClassLoader();
        ClassLoader parent = system == null ? null : system.getParent();
        return parent;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (isFrameworkClass(name) && frameworkLoader != null) {
            Class<?> loaded = frameworkLoader.loadClass(name);
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
        return super.loadClass(name, resolve);
    }

    private static boolean isFrameworkClass(String className) {
        for (String prefix : FRAMEWORK_PREFIXES) {
            // 前缀表里既有「包前缀」（以 '.' 结尾）也有「精确类名」（Xposed 塞进
            // android.* 的那几个类，见 FRAMEWORK_PREFIXES 的注释）。精确类名不能用
            // startsWith：那会把 XModuleResourcesFoo 之类也算进来。
            if (prefix.endsWith(".") ? className.startsWith(prefix) : className.equals(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 类加载器链的可读描述，用于「模块没生效」时的排查日志。
     *
     * <p>第一项是模块自己的加载器（应当是 {@code dalvik.system.DexClassLoader}），
     * 后面是它的父链。模块拒绝加载时，这行日志能直接看出它看到的是什么。</p>
     */
    public static String describeChain(ClassLoader loader) {
        List<String> names = new ArrayList<>();
        ClassLoader current = loader;
        int guard = 0;
        while (current != null && guard < 8) {
            names.add(current.getClass().getName());
            current = current.getParent();
            guard++;
        }
        StringBuilder builder = new StringBuilder();
        for (String name : names) {
            if (builder.length() > 0) {
                builder.append(" -> ");
            }
            builder.append(name);
        }
        return builder.toString();
    }
}
