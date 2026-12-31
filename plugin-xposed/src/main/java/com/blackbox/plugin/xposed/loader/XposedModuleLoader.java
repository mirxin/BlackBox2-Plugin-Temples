package com.blackbox.plugin.xposed.loader;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;

import de.robv.android.xposed.IXposedHookInitPackageResources;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XposedBridge;
import xin.micro.blackbox.utils.FileUtils;
import com.blackbox.plugin.xposed.XposedLog;
import com.blackbox.plugin.xposed.XposedPaths;

/**
 * 把一个 Xposed 模块 APK 变成可调用的 {@link LoadedXposedModule}。
 *
 * <p>三步，与真实 Xposed 的 {@code XposedInit.loadModule} 对应：</p>
 * <ol>
 *   <li>读 {@code assets/xposed_init}，得到入口类名列表（一行一个，{@code #} 开头是注释）；</li>
 *   <li>把 APK 里的 {@code lib/arm64-v8a/*.so} 解到 {@code <plugin-data>/lib/<id>}，
 *       供模块的 native 部分使用（很多模块带 native）；</li>
 *   <li>建 {@link DexClassLoader} 并实例化每个入口，按实现的接口分到三个列表里。</li>
 * </ol>
 *
 * <p><b>类加载器必须是标准的 {@link DexClassLoader}</b>，父加载器换成
 * {@link XposedFrameworkParentLoader}：那是一个只放行框架前缀、其余全部交给
 * BootClassLoader 的父加载器。这样模块自己的类自然优先（父加载器根本拿不到），
 * 同时又不会看到宿主 APK 里被 R8 改过名的同名类 —— 与真实 Xposed 里「模块的父加载器
 * 是 BootClassLoader」一致。</p>
 *
 * <p>不要改回自定义子类：很多带 native 的模块会检查自己的加载器类名，不是
 * {@code dalvik.system.DexClassLoader} 就拒绝注册，表现为「加载成功但 hook 数为 0」
 * （模块日志里是 {@code Unsupported class loader}）。详见
 * {@link XposedFrameworkParentLoader} 的注释。</p>
 */
final class XposedModuleLoader {

    /** 模块声明的入口清单，Xposed 规范里的固定路径。 */
    private static final String INIT_ENTRY = "assets/xposed_init";
    /** 兼容部分老模块写错的后缀。 */
    private static final String INIT_ENTRY_ALT = "assets/xposed_init.txt";

    private static final String ABI_DIR = "lib/arm64-v8a/";

    private static final int MAX_INIT_BYTES = 64 * 1024;

    private XposedModuleLoader() {
    }

    /**
     * 加载模块。
     *
     * @param moduleId 配置里的 id（目录名 / 日志前缀）
     * @param apk      模块 APK
     * @return 加载结果；入口为空或全部实例化失败时返回 null
     */
    static LoadedXposedModule load(String moduleId, File apk) {
        if (apk == null || !apk.isFile()) {
            XposedLog.stage(moduleId, XposedLog.LOADER, "APK 不存在：" + apk);
            return null;
        }
        XposedLog.stage(moduleId, XposedLog.LOADER, "开始加载 " + apk
                + " (" + apk.length() + " bytes)");
        String[] entries = readEntryNames(moduleId, apk);
        if (entries.length == 0) {
            XposedLog.stage(moduleId, XposedLog.LOADER,
                    "没有可用入口（" + INIT_ENTRY + " 缺失或为空），放弃加载");
            return null;
        }

        File nativeDir = XposedPaths.nativeDir(moduleId);
        try {
            extractNativeLibraries(moduleId, apk, nativeDir);
        } catch (IOException e) {
            // 解压失败不致命：纯 Java 模块没有 .so，带 so 的模块才会用到它
            XposedLog.stageError(moduleId, XposedLog.LOADER,
                    "解压 native 库失败（纯 Java 模块可忽略）", e);
        }

        File odexDir = XposedPaths.odexDir(moduleId);
        FileUtils.mkdirs(odexDir);
        // 只给本模块自己的解压目录：共享的 <plugin-data>/lib 是历史布局，里面
        // 可能留着其它模块或旧版本的 libplugin.so（同名），System.loadLibrary
        // 会按搜索顺序把它当成本模块的 native 库加载，表现是模块的 native 代码
        // 在固定偏移崩溃（日志里的加载路径是 lib/arm64-v8a/libplugin.so 而不是
        // lib/<moduleId>/libplugin.so）。这里不做向后兼容。
        String nativePath = nativeDir.getAbsolutePath();

        // APK 必须是只读的，否则 ART 直接拒绝：
        //   SecurityException: Writable dex file '<path>' is not allowed.
        // DexFile.openDexFileNative 一进来就用 access(W_OK) 判定，权限是 0664 的 APK
        // 一定打不开。插件系统对它的 classes.dex 做过同样的 chmod（PluginManager），
        // 模块这条路径此前漏了。这里做两件事：能 chmod 就 chmod；chmod 之后仍可写
        // （只读挂载 / 权限被改）就复制一份到私有目录再加载。
        File dexSource = ensureReadableDex(moduleId, apk);

        DexClassLoader classLoader;
        try {
            // 类加载器写死成 dalvik.system.DexClassLoader，父加载器是一个只放行框架
            // 前缀的中间层。不要换成自定义子类：部分模块靠加载器类名判断自己是否被
            // 私有加载器接管，认不出来就直接不注册 native。
            classLoader = new DexClassLoader(dexSource.getAbsolutePath(),
                    odexDir.getAbsolutePath(), nativePath,
                    new XposedFrameworkParentLoader(XposedBridge.class.getClassLoader()));
        } catch (Throwable t) {
            XposedLog.stageError(moduleId, XposedLog.LOADER,
                    "创建 DexClassLoader 失败（" + XposedLog.describe(t) + "）", t);
            return null;
        }
        XposedLog.stage(moduleId, XposedLog.LOADER, "DexClassLoader 就绪 odex="
                + odexDir.getAbsolutePath() + " 链="
                + XposedFrameworkParentLoader.describeChain(classLoader));

        LoadedXposedModule module = new LoadedXposedModule(moduleId, apk, classLoader, entries);
        for (String entryName : entries) {
            instantiateEntry(module, entryName);
        }
        if (module.getLoadPackageHooks().isEmpty()
                && module.getZygoteHooks().isEmpty()
                && module.getResourceHooks().isEmpty()) {
            XposedLog.w("module " + moduleId + ": 声明的 " + entries.length
                    + " 个入口全部实例化失败或未实现任何 Xposed 接口");
            return null;
        }
        XposedLog.i("module " + moduleId + " 加载完成：loadPackage="
                + module.getLoadPackageHooks().size()
                + " initZygote=" + module.getZygoteHooks().size()
                + " resources=" + module.getResourceHooks().size());
        return module;
    }

    private static void instantiateEntry(LoadedXposedModule module, String entryName) {
        String moduleId = module.getModuleId();
        Object instance;
        try {
            Class<?> clazz = module.getClassLoader().loadClass(entryName);
            instance = clazz.getDeclaredConstructor().newInstance();
        } catch (NoClassDefFoundError e) {
            // 最常见：模块自己的类加载不到（缺 dex / 类名写错 / 用了 api82 没有的符号）
            XposedLog.stageError(moduleId, XposedLog.LOADER,
                    "入口类加载失败 " + entryName + "（" + XposedLog.describe(e) + "）", e);
            return;
        } catch (Throwable t) {
            // 单个入口坏掉不影响同模块的其它入口
            XposedLog.stageError(moduleId, XposedLog.LOADER,
                    "入口实例化失败 " + entryName + "（" + XposedLog.describe(t) + "）", t);
            return;
        }

        boolean matched = false;
        if (instance instanceof IXposedHookLoadPackage) {
            module.addLoadPackageHook((IXposedHookLoadPackage) instance);
            matched = true;
        }
        if (instance instanceof IXposedHookZygoteInit) {
            module.addZygoteHook((IXposedHookZygoteInit) instance);
            matched = true;
        }
        if (instance instanceof IXposedHookInitPackageResources) {
            module.addResourceHook((IXposedHookInitPackageResources) instance);
            matched = true;
            // 资源 hook 会被调用（见 XposedSupport.installModule），但 res 恒为 null
            // —— 本框架没有 zygote，换不掉访客的 Resources。提前说清楚，
            // 免得模块作者以为是 hook 没生效。
            XposedLog.stage(moduleId, XposedLog.LOADER, "入口 " + entryName
                    + " 实现了 IXposedHookInitPackageResources：该入口会被调用，但 "
                    + "resparam.res 恒为 null（本框架没有 zygote 注入点，换不掉访客的 "
                    + "Resources）。模块自己的资源（XModuleResources）可用");
        }
        if (!matched) {
            XposedLog.stage(moduleId, XposedLog.LOADER, "入口 " + entryName
                    + " 没有实现任何 Xposed 入口接口（IXposedHookLoadPackage / "
                    + "IXposedHookZygoteInit / IXposedHookInitPackageResources）");
        }
    }

    /**
     * 读 {@code assets/xposed_init}：每行一个入口类名，忽略空行与 {@code #} 注释。
     */
    private static String[] readEntryNames(String moduleId, File apk) {
        List<String> names = new ArrayList<>();
        try (ZipFile zipFile = new ZipFile(apk)) {
            ZipEntry entry = zipFile.getEntry(INIT_ENTRY);
            if (entry == null) {
                entry = zipFile.getEntry(INIT_ENTRY_ALT);
            }
            if (entry == null || entry.isDirectory()) {
                XposedLog.w("module " + moduleId + ": " + apk.getName()
                        + " 里没有 " + INIT_ENTRY + "，不是 Xposed 模块");
                return new String[0];
            }
            byte[] content = readEntry(zipFile, entry, MAX_INIT_BYTES);
            // Windows 记事本保存的文件常带 UTF-8 BOM，直接 trim 不掉，会让第一个类名
            // 变成 "\uFEFFcom.example.Entry" → ClassNotFoundException。
            String text = new String(content, Charset.forName("UTF-8"));
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }
            for (String line : text.split("\\r?\\n")) {
                String name = line.trim();
                if (name.isEmpty() || name.startsWith("#")) {
                    continue;
                }
                // 有些模块在行尾写了注释，例如 "com.x.Entry  # main"
                int comment = name.indexOf('#');
                if (comment > 0) {
                    name = name.substring(0, comment).trim();
                }
                if (name.isEmpty() || !isValidClassName(name)) {
                    XposedLog.w("module " + moduleId + ": 忽略非法入口类名 " + name);
                    continue;
                }
                if (!names.contains(name)) {
                    names.add(name);
                }
            }
            XposedLog.i("module " + moduleId + ": " + INIT_ENTRY + " 声明了 "
                    + names.size() + " 个入口 " + names);
        } catch (IOException e) {
            XposedLog.e("module " + moduleId + ": unable to read " + INIT_ENTRY, e);
            return new String[0];
        }
        return names.toArray(new String[0]);
    }

    /**
     * 粗校验类名：必须形如 {@code a.b.C} 或 {@code a.b.C$D}。
     *
     * <p>不校验类是否存在（那要 loadClass），只挡掉「路径写成 {@code assets/...}」
     * 「带空格」「带了 {@code .java} 后缀」这类手写错误 —— 它们会让 loadClass 抛
     * 一个很难看懂的 ClassNotFoundException。</p>
     */
    private static boolean isValidClassName(String name) {
        if (!name.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")) {
            return false;
        }
        return !name.endsWith(".class") && !name.endsWith(".java");
    }

    private static byte[] readEntry(ZipFile zipFile, ZipEntry entry, int limit) throws IOException {
        try (InputStream input = zipFile.getInputStream(entry)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    throw new IOException(entry.getName() + " exceeds " + limit + " bytes");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }


    /**
     * 保证喂给 {@link DexClassLoader} 的文件「存在、可读、不可写」。
     *
     * <p>ART 的 {@code DexFile.openDexFileNative} 会拒绝可写的 dex：
     * {@code SecurityException: Writable dex file '...' is not allowed.}。
     * 模块 APK 是从外部推/导入的，权限通常是 0664，所以加载前必须先去掉写位。</p>
     *
     * <p>如果 chmod 不生效（文件在只读挂载上、或被别的 SELinux 域限制），退化成
     * 「复制一份到 {@code <plugin-data>/dex/<id>/}」—— 那一份是我们自己建的，
     * 权限可控（不放 odex/，那是 ART 的输出目录）。</p>
     *
     * @return 实际应该加载的文件
     */
    private static File ensureReadableDex(String moduleId, File apk) {
        if (apk.canWrite()) {
            try {
                FileUtils.chmod(apk.getAbsolutePath(), FileUtils.FileMode.MODE_IRUSR
                        | FileUtils.FileMode.MODE_IRGRP | FileUtils.FileMode.MODE_IROTH);
                XposedLog.d(XposedLog.LOADER + "module " + moduleId
                        + ": 已把 APK 设为只读（ART 要求）");
            } catch (Exception e) {
                XposedLog.stageError(moduleId, XposedLog.LOADER,
                        "无法把 APK 设为只读，尝试复制副本：" + XposedLog.describe(e), e);
            }
        }
        if (!apk.canWrite()) {
            return apk;
        }
        // 仍然可写：复制到我们自己的目录。
        // 注意不能放 odex/ —— 那是 DexClassLoader 的 dex 输出目录，
        // 在里面塞一个 .apk 会被 ART 当成待优化产物扫到。
        File copy = new File(XposedPaths.dexCopyDir(moduleId), apk.getName());
        try {
            FileUtils.mkdirs(copy.getParentFile());
            copy.delete();
            FileUtils.copyFile(apk, copy);
            FileUtils.chmod(copy.getAbsolutePath(), FileUtils.FileMode.MODE_IRUSR
                    | FileUtils.FileMode.MODE_IRGRP | FileUtils.FileMode.MODE_IROTH);
            XposedLog.stage(moduleId, XposedLog.LOADER,
                    "APK 无法就地设为只读，已复制到 " + copy);
            return copy;
        } catch (Exception e) {
            // 复制也失败：仍然用原文件试一次，让上层打真正的失败原因
            XposedLog.stageError(moduleId, XposedLog.LOADER,
                    "复制 APK 副本失败，直接用原文件尝试：" + XposedLog.describe(e), e);
            return apk;
        }
    }
    /**
     * 把 APK 里的 {@code lib/arm64-v8a/*.so} 解到 {@code <plugin-data>/lib/<id>}。
     *
     * <p>直接解到磁盘而不是用 {@code ApplicationInfo.nativeLibraryDir}：模块是以
     * 「共享库」身份被 load 的，框架不会替它做 native lib 安装，只有这样才能让模块
     * 内部的 {@code System.loadLibrary()} 找到自己的 so（DexClassLoader 的
     * nativeLibraryDir 已经指到这里）。解出来的 so 会被 chmod 成只读 + 可执行，
     * 与插件模块的处理保持一致（见 {@code PluginManager}）。</p>
     */
    private static void extractNativeLibraries(String moduleId, File apk, File nativeDir)
            throws IOException {
        try (ZipFile zipFile = new ZipFile(apk)) {
            java.util.Enumeration<? extends ZipEntry> entries = zipFile.entries();
            boolean any = false;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith(ABI_DIR) || !name.endsWith(".so")) {
                    continue;
                }
                String fileName = name.substring(ABI_DIR.length());
                if (fileName.isEmpty() || fileName.indexOf('/') >= 0) {
                    // 只接受 lib/<abi>/xxx.so 这一层，防止 zip 里带路径穿越
                    XposedLog.w("module " + moduleId + ": skip unexpected native entry " + name);
                    continue;
                }
                if (!nativeDir.isDirectory() && !nativeDir.mkdirs()) {
                    throw new IOException("unable to create " + nativeDir);
                }
                File target = new File(nativeDir, fileName);
                // 已解压过且内容一致才跳过。不能只比大小：模块升级后 native 库
                // 同尺寸很常见，旧文件留下来会让新模块的 Java 配旧 native，
                // 在模块自己的混淆代码里崩。校验用中央目录里的 CRC32，省一次
                // 解压；不一致就删掉重写（也避开上次 chmod 0444 的写不进去）。
                if (extractedMatches(target, entry)) {
                    continue;
                }
                // 必须显式删掉旧文件：它是上次 chmod 过的 0444 只读文件，
                // 直接 new FileOutputStream(target) 会 EACCES。
                if (target.exists() && !target.delete()) {
                    XposedLog.stage(moduleId, XposedLog.LOADER,
                            "无法删除旧的 native 库 " + target + "，跳过该文件");
                    continue;
                }
                try (InputStream input = new BufferedInputStream(zipFile.getInputStream(entry));
                     FileOutputStream output = new FileOutputStream(target)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }
                } catch (IOException e) {
                    // 单个 .so 失败不再中断整轮：有的模块把无关的 androidx .so 也打了进去，
                    // 因为一个文件失败而放弃其它 native 库没有道理。
                    XposedLog.stageError(moduleId, XposedLog.LOADER,
                            "解压 " + fileName + " 失败，跳过：" + XposedLog.describe(e), e);
                    target.delete();
                    continue;
                }
                try {
                    FileUtils.chmod(target.getAbsolutePath(), FileUtils.FileMode.MODE_IRUSR
                            | FileUtils.FileMode.MODE_IXUSR | FileUtils.FileMode.MODE_IRGRP
                            | FileUtils.FileMode.MODE_IXGRP | FileUtils.FileMode.MODE_IROTH
                            | FileUtils.FileMode.MODE_IXOTH);
                } catch (Exception e) {
                    // chmod 失败不影响 dlopen（能读就能加载），只记日志
                    XposedLog.stage(moduleId, XposedLog.LOADER,
                            "chmod " + fileName + " 失败（忽略）：" + XposedLog.describe(e));
                }
                any = true;
            }
            if (any) {
                XposedLog.stage(moduleId, XposedLog.LOADER,
                        "native 库已就绪 " + nativeDir);
            }
        }
    }

    /**
     * 目标文件是否就是这个 zip 条目的完整内容（大小 + CRC32）。
     *
     * <p>{@link ZipEntry#getCrc()} 对 {@link ZipFile} 读出的条目总是可用的；取不到
     * （-1）或读文件失败一律当作不匹配，宁可多解压一次。</p>
     */
    private static boolean extractedMatches(File target, ZipEntry entry) {
        if (!target.isFile() || entry.getSize() <= 0 || target.length() != entry.getSize()) {
            return false;
        }
        final long expected = entry.getCrc();
        if (expected < 0) {
            return false;
        }
        final CRC32 crc = new CRC32();
        try (InputStream input = new FileInputStream(target)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                crc.update(buffer, 0, read);
            }
        } catch (IOException e) {
            return false;
        }
        return crc.getValue() == expected;
    }
}
