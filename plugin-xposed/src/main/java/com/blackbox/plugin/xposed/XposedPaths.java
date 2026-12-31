package com.blackbox.plugin.xposed;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Xposed 运行期用到的全部路径。
 *
 * <p>根目录是插件的私有数据目录（{@code <virtual>/cache/plugin-data/xposed/}，由
 * {@code PluginApi#getPluginDataDir()} 给出）。它是<b>整个宿主共享</b>的一份：所有进程读
 * 同一个 {@code config.json}，模块归档也只有一份，作用域由配置里的 scope 决定，不按访客
 * 拷贝 —— 这正是 {@code cache/plugin-data/<id>/} 的语义（插件升级不清空，各进程同一路径）。</p>
 *
 * <pre>
 * &lt;plugin-data&gt;/
 * ├── config.json          启动时读取的配置（唯一入口）
 * ├── &lt;id&gt;.apk             模块归档（Xposed 模块就是普通 APK）
 * ├── lib/&lt;id&gt;/            从模块 APK 里解出来的 lib/arm64-v8a/*.so
 * ├── odex/&lt;id&gt;/           DexClassLoader 的优化目录（每个模块一份）
 * └── prefs/                XSharedPreferences 读取的 XML 目录
 * </pre>
 *
 * <p><b>本类不依赖任何宿主内部类</b>：插件在运行期只能通过
 * {@code xin.micro.blackbox.share.plugins.*} 这套 ABI 与宿主打交道，具体目录由
 * {@link #init(File, File)} 在插件加载时注入。</p>
 */
public final class XposedPaths {
    private static final String CONFIG = "config.json";

    /** 老版本（box-xposed 还是核心模块时）的目录：{@code <virtual>/cache/xposed}。 */
    private static final String LEGACY_RELATIVE = "cache/xposed";

    /** 插件数据目录（{@code PluginApi#getPluginDataDir()}），由 Entry 在 onLoad 时注入。 */
    private static volatile File pluginDataDir;
    /** 虚拟树根（{@code PluginApi#getVirtualRoot()}），由 Entry 在 onLoad 时注入。 */
    private static volatile File virtualRoot;

    private XposedPaths() {
    }

    /**
     * 注入运行期目录。由插件的入口在 {@code onLoad} 里调用一次（每个进程都会调）。
     *
     * <p>第一次注入时会把老版本遗留的 {@code <plugin-data>/} 里的配置与模块 APK 迁过来：
     * Xposed 从核心模块改成插件后目录换了位置，不迁移的话老用户会看到「模块全没了」。</p>
     *
     * @param pluginData 插件私有数据目录（{@code PluginApi#getPluginDataDir()}）
     * @param virtual    虚拟树根（{@code PluginApi#getVirtualRoot()}），可为 null
     */
    public static synchronized void init(File pluginData, File virtual) {
        pluginDataDir = pluginData;
        virtualRoot = virtual;
        migrateLegacy(virtual);
    }

    /** 把老目录里的 config.json 与 *.apk 搬到新目录（只搬一次，新目录已有配置就不动）。 */
    private static void migrateLegacy(File virtual) {
        if (virtual == null || pluginDataDir == null) {
            return;
        }
        File legacy = new File(virtual, LEGACY_RELATIVE);
        if (!legacy.isDirectory()) {
            return;
        }
        File config = new File(pluginDataDir, CONFIG);
        if (config.isFile()) {
            // 已经在新位置了，说明迁过了（或用户手工建的），不再动老目录
            return;
        }
        File[] files = legacy.listFiles();
        if (files == null || files.length == 0) {
            return;
        }
        boolean migrated = false;
        for (File source : files) {
            if (!source.isFile()) {
                continue;
            }
            String name = source.getName();
            if (!CONFIG.equals(name) && !name.endsWith(".apk")) {
                continue;
            }
            try {
                copy(source, new File(pluginDataDir, name));
                migrated = true;
            } catch (IOException ignored) {
                // 迁移失败不能挡住插件加载：用户还能手工放文件
            }
        }
        if (migrated) {
            XposedLog.i("已将老目录 " + legacy + " 的 Xposed 配置迁移到 " + pluginDataDir);
        }
    }

    private static void copy(File source, File destination) throws IOException {
        File parent = destination.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("unable to create " + parent);
        }
        try (InputStream input = new FileInputStream(source);
             OutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        }
    }

    /** Xposed 根目录（= 插件私有数据目录）。 */
    public static File root() {
        File data = pluginDataDir;
        if (data == null) {
            throw new IllegalStateException("XposedPaths is not initialized");
        }
        return data;
    }

    /** 虚拟树根（含 {@code data/user/<id>/<pkg>/shared_prefs}）；未注入时为 null。 */
    public static File virtualRoot() {
        return virtualRoot;
    }

    /** {@code <root>/config.json} */
    public static File configFile() {
        return new File(root(), CONFIG);
    }

    /** 模块归档所在目录：与 config.json 同一个目录。 */
    public static File modulesDir() {
        return root();
    }

    /** 模块 APK：{@code <root>/<apkName>} */
    public static File moduleApk(String apkName) {
        return new File(root(), apkName);
    }

    /** DexClassLoader 的 odex 目录 */
    public static File odexDir(String moduleId) {
        return new File(new File(root(), "odex"), moduleId);
    }

    /**
     * APK 副本目录。
     *
     * <p>正常情况下不需要它 —— 模块 APK 会被 chmod 成只读直接加载。只有 chmod
     * 不生效（只读挂载 / 权限受限）时，才把 APK 复制到这里再用。不能复用
     * {@link #odexDir(String)}：那是 {@code DexClassLoader} 的 dex 输出目录，
     * 里面出现 {@code .apk} 会被 ART 当成待优化产物扫到。</p>
     */
    public static File dexCopyDir(String moduleId) {
        return new File(new File(root(), "dex"), moduleId);
    }

    /** 从模块 APK 解出来的 native 库目录，同时作为 DexClassLoader 的 nativeLibraryDir */
    public static File nativeDir(String moduleId) {
        return new File(new File(root(), "lib"), moduleId);
    }

    /** XSharedPreferences 的 XML 根目录 */
    public static File prefsDir() {
        return new File(root(), "prefs");
    }
}
