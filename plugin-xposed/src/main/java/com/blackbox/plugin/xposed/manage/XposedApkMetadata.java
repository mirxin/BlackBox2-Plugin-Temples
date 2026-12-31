package com.blackbox.plugin.xposed.manage;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;

import com.blackbox.plugin.xposed.XposedLog;

/**
 * 读 APK 的 AndroidManifest 元数据，主要用于拿 {@code xposedminversion}。
 *
 * <p>Xposed 模块在 manifest 里声明</p>
 * <pre>
 *   &lt;meta-data android:name="xposedminversion" android:value="82"/&gt;
 *   &lt;meta-data android:name="xposeddescription" android:value="..."/&gt;
 *   &lt;meta-data android:name="xposedmodule" android:value="true"/&gt;
 * </pre>
 * <p>{@code xposedminversion} 是模块<b>编译时针对的 Xposed API 版本</b>。如果它明显高于
 * 本框架实现的 82（例如 93 对应 LSPosed 的扩展 API），模块很可能用到 api82 里不存在
 * 的类或方法，加载时就会 {@code NoSuchMethodError} / {@code NoClassDefFoundError} ——
 * 这是「模块装了但不生效」最常见的原因之一，所以要在界面上直接显示出来。</p>
 *
 * <p>解析走 {@link PackageManager#getPackageArchiveInfo}：不需要安装，也不会加载 APK 的
 * 代码。API 33 起用 {@code ApplicationInfo.sourceDir} 侧的 flag 组合，老版本沿用
 * {@code GET_META_DATA}。</p>
 */
final class XposedApkMetadata {

    static final String META_MIN_VERSION = "xposedminversion";
    static final String META_DESCRIPTION = "xposeddescription";
    static final String META_MODULE = "xposedmodule";

    private XposedApkMetadata() {
    }

    /** 读出来的元数据；读不到时各字段为 null。 */
    static final class Info {
        final String minVersion;
        final String description;
        final String packageName;
        final int versionCode;
        final String versionName;

        Info(String minVersion, String description, String packageName,
             int versionCode, String versionName) {
            this.minVersion = minVersion;
            this.description = description;
            this.packageName = packageName;
            this.versionCode = versionCode;
            this.versionName = versionName;
        }

        boolean isEmpty() {
            return minVersion == null && description == null && packageName == null;
        }
    }

    /**
     * @param context 任意可用 Context（宿主 UI 或访客进程）
     * @param apk     模块 APK
     * @return 读不到时返回一个字段全 null 的 {@link Info}，不抛异常
     */
    static Info read(Context context, File apk) {
        if (context == null || apk == null || !apk.isFile()) {
            return new Info(null, null, null, 0, null);
        }
        try {
            PackageInfo packageInfo = parse(context, apk);
            if (packageInfo == null || packageInfo.applicationInfo == null) {
                return new Info(null, null, null, 0, null);
            }
            ApplicationInfo appInfo = packageInfo.applicationInfo;
            android.os.Bundle metaData = appInfo.metaData;
            String minVersion = null;
            String description = null;
            if (metaData != null) {
                // 用 getString 而不是 get：Bundle.get 在 API 33 起已废弃，且
                // xposedminversion 在官方模板里就是 String（个别写 int 的交给兼容分支）
                minVersion = metaString(metaData, META_MIN_VERSION);
                description = metaString(metaData, META_DESCRIPTION);
            }
            return new Info(minVersion, description, packageInfo.packageName,
                    (int) packageInfo.getLongVersionCode(), packageInfo.versionName);
        } catch (Throwable t) {
            // 读 manifest 失败不该让整个管理界面挂掉：模块本身可能还能加载
            XposedLog.w("读取模块元数据失败 " + apk.getName() + ": " + t);
            return new Info(null, null, null, 0, null);
        }
    }

    private static PackageInfo parse(Context context, File apk) {
        PackageManager packageManager = context.getPackageManager();
        String path = apk.getAbsolutePath();
        // GET_META_DATA 在 API 33 起仍有效；显式走老 flag 分支，避免用不存在的常量
        int flags = PackageManager.GET_META_DATA;
        PackageInfo info = packageManager.getPackageArchiveInfo(path, flags);
        if (info != null) {
            return info;
        }
        return null;
    }

    /**
     * 取 meta-data 的值并转成字符串。
     *
     * <p><b>只用 {@code Bundle.get(String)}，不用 {@code getString(String)}</b>：
     * typed getter 在类型不符时会调 {@code Bundle.typeWarning} 打一条带完整调用栈的
     * {@code W Bundle} 日志（模块把 {@code xposedminversion} 写成 int 而不是字符串就会
     * 命中，而项目默认的 logcat 过滤里会看到我们自己的栈帧，非常像错误）。
     * {@code get()} 取值不做类型校验，String / Integer 都能原样拿到。</p>
     *
     * <p>{@code get(String)} 在 API 33 起标了 deprecated（建议用 typed getter），
     * 但为了上面这个原因继续用，行为在各版本一致。</p>
     */
    @SuppressWarnings("deprecation")
    private static String metaString(android.os.Bundle metaData, String key) {
        Object raw;
        try {
            raw = metaData.get(key);
        } catch (ClassCastException e) {
            // 极少数 ROM 的 Bundle 实现会有额外类型校验
            return null;
        }
        return raw == null ? null : String.valueOf(raw);
    }

    /** 供 UI 展示：{@code "82"} / {@code "未声明"}。 */
    static String formatMinVersion(Info info) {
        if (info == null || info.minVersion == null || info.minVersion.trim().isEmpty()) {
            return null;
        }
        return info.minVersion.trim();
    }

    /**
     * 判断模块声明的 API 版本是否**高于**本框架实现的版本。
     *
     * <p>高于 82 不一定是错（模块可能只是随手写了 93 但只用 api82 的接口），
     * 但它是最需要提醒的一条诊断，界面上标黄。</p>
     *
     * @return 版本号；无法解析时返回 -1
     */
    static int parseApiVersion(String text) {
        if (text == null) {
            return -1;
        }
        try {
            // 官方写法是纯数字；个别模块写 "82.0" 之类，取整数部分
            String trimmed = text.trim();
            int dot = trimmed.indexOf('.');
            if (dot > 0) {
                trimmed = trimmed.substring(0, dot);
            }
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
