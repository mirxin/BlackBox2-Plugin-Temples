package com.blackbox.plugin.xposed.manage;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import xin.micro.blackbox.BEnvironmentX;

/**
 * 列出 BlackBox 虚拟空间里已安装的应用，供作用域选择界面使用。
 *
 * <p>作用域决定「模块要不要进某个访客进程」，访客只能是 BlackBox 里装过的应用，所以
 * 这里<b>不</b>读设备上装了什么 —— 设备装了但没导入 BlackBox 的应用永远不会出现在
 * 访客进程里，列出来只会让用户选到永远不会生效的条目。</p>
 *
 * <p>数据源就是虚拟树本身：{@code <virtual>/data/app/<pkg>/}，一个目录一个包，
 * {@code base.apk} 是导入时拷进来的副本，{@code package.conf} 是宿主写下的安装记录。
 * 宿主的 {@code Settings.scanPackage()} 用的也是同一套判据（缺 {@code package.conf}
 * 的目录会被当坏包删掉），这里保持一致，于是列表与宿主「应用」页看到的完全一样。</p>
 *
 * <p>不走 {@code BPackageManager} 有两个原因：一是它在 {@code box-client} 里，插件虽然
 * 编译期可见但运行期要靠宿主进程提供，UI 一旦在服务没起来的时机被打开就会抛；二是
 * 作用域只有「包名」一个维度（见 {@link com.blackbox.plugin.xposed.config.XposedScope}），
 * 不需要按 userId 分组。文件系统判据足够，而且不引入任何跨进程调用。</p>
 *
 * <p>显示名优先从 {@code base.apk} 读：{@code getPackageArchiveInfo} 拿到
 * {@link PackageInfo} 后把 {@code sourceDir} 指向虚拟树里的副本再取 label，这样能拿到
 * 应用自己声明的名字而不必让宿主打开那个包。读不到（APK 未下载完 / 被手工删掉 /
 * 系统应用是引用安装没有副本）就退回宿主自带的同名包，最后才退回包名本身。</p>
 */
public final class VirtualAppScanner {

    /** 一个可选的作用域条目。 */
    public static final class AppEntry {
        private final String packageName;
        private final String label;
        private final boolean apkPresent;

        AppEntry(String packageName, String label, boolean apkPresent) {
            this.packageName = packageName;
            this.label = label;
            this.apkPresent = apkPresent;
        }

        public String getPackageName() {
            return packageName;
        }

        /** 应用显示名；取不到时退回包名。 */
        public String getLabel() {
            return label;
        }

        /** {@code base.apk} 是否在虚拟树里；系统应用是引用安装，没有副本。 */
        public boolean isApkPresent() {
            return apkPresent;
        }
    }

    private VirtualAppScanner() {
    }

    /** 扫出 BlackBox 里全部已安装应用，按显示名排序。 */
    public static List<AppEntry> scan(Context context) {
        List<AppEntry> apps = new ArrayList<>();
        if (context == null) {
            return apps;
        }
        File appRoot = BEnvironmentX.PrivateRoot.Data.App.getDir();
        File[] packageDirs;
        try {
            packageDirs = appRoot.listFiles();
        } catch (Throwable t) {
            // 虚拟树还没建出来 / 存储被卸载
            return apps;
        }
        if (packageDirs == null) {
            return apps;
        }
        PackageManager packageManager = context.getPackageManager();
        for (File packageDir : packageDirs) {
            if (packageDir == null || !packageDir.isDirectory()) {
                continue;
            }
            String packageName = packageDir.getName();
            if (packageName.isEmpty() || packageName.startsWith(".")) {
                continue;
            }
            // 与宿主 Settings 同一判据：没有 package.conf 的目录不是有效安装
            if (!BEnvironmentX.PrivateRoot.System.Config.getPackageConf(packageName).isFile()) {
                continue;
            }
            File baseApk = BEnvironmentX.PrivateRoot.Data.App.Apk.getBaseApk(packageName);
            boolean present;
            try {
                present = baseApk.isFile();
            } catch (Throwable t) {
                present = false;
            }
            apps.add(new AppEntry(packageName, resolveLabel(packageManager, packageName, baseApk),
                    present));
        }
        final Collator collator = Collator.getInstance();
        Collections.sort(apps, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry left, AppEntry right) {
                int byLabel = collator.compare(left.getLabel(), right.getLabel());
                if (byLabel != 0) {
                    return byLabel;
                }
                return left.getPackageName().compareToIgnoreCase(right.getPackageName());
            }
        });
        return apps;
    }

    private static String resolveLabel(PackageManager packageManager, String packageName,
                                       File baseApk) {
        String fromArchive = labelFromApk(packageManager, baseApk);
        if (fromArchive != null) {
            return fromArchive;
        }
        String fromHost = labelFromHost(packageManager, packageName);
        if (fromHost != null) {
            return fromHost;
        }
        return packageName;
    }

    /**
     * 从虚拟树里的 {@code base.apk} 读显示名。
     *
     * <p>{@code getPackageArchiveInfo} 解析的是「一个还没安装的 APK」，资源路径默认指向
     * 设备上的原位置；不把 {@code sourceDir}/{@code publicSourceDir} 改成副本路径，
     * {@code loadLabel} 会因为找不到资源包而返回包名。副作用是解析结果只用来读 label，
     * 不能拿去当已安装应用的信息用。</p>
     */
    private static String labelFromApk(PackageManager packageManager, File baseApk) {
        if (baseApk == null) {
            return null;
        }
        try {
            if (!baseApk.isFile()) {
                return null;
            }
            String path = baseApk.getAbsolutePath();
            PackageInfo archive = packageManager.getPackageArchiveInfo(path, 0);
            if (archive == null || archive.applicationInfo == null) {
                return null;
            }
            ApplicationInfo info = archive.applicationInfo;
            info.sourceDir = path;
            info.publicSourceDir = path;
            CharSequence label = packageManager.getApplicationLabel(info);
            if (label != null && label.length() > 0) {
                return label.toString();
            }
        } catch (Throwable ignored) {
            // APK 损坏 / 资源解析失败：退回宿主同名包
        }
        return null;
    }

    private static String labelFromHost(PackageManager packageManager, String packageName) {
        try {
            ApplicationInfo info = packageManager.getApplicationInfo(packageName, 0);
            if (info == null) {
                return null;
            }
            CharSequence label = packageManager.getApplicationLabel(info);
            if (label != null && label.length() > 0) {
                return label.toString();
            }
        } catch (Throwable ignored) {
            // 宿主上也没有这个包（纯虚拟应用且 APK 已丢）：调用方退回包名
        }
        return null;
    }
}
