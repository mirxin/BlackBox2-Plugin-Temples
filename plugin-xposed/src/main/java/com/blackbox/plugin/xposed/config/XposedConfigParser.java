package com.blackbox.plugin.xposed.config;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

import com.blackbox.plugin.xposed.XposedLog;
import com.blackbox.plugin.xposed.XposedPaths;

/**
 * 读取并校验 {@code <plugin-data>/config.json}。
 *
 * <p>解析策略是「<b>单条容错</b>」：某个模块条目写坏了（缺 id、id 非法、scope 类型不对）
 * 只跳过这一条并打日志，其余模块照常生效；只有整份 JSON 语法错误或
 * {@code apiVersion} 不受支持时才整体降级成 {@link XposedConfig#empty()}。</p>
 *
 * <p>整个类没有任何「读取失败就抛异常」的路径 —— 配置失效不能让访客进程起不来。</p>
 */
public final class XposedConfigParser {

    /** 配置文件体积上限：正常只有几 KB，超了必然是写坏了或不是配置。 */
    private static final int MAX_CONFIG_BYTES = 256 * 1024;

    /** 模块 id 只允许英文标识符，它同时要作为目录名 / 日志前缀使用。 */
    public static final String ID_PATTERN = "[A-Za-z][A-Za-z0-9_.-]*";

    /**
     * 只允许同目录下的普通 APK 文件名，避免 {@code ../../} 越出插件数据目录。
     * 管理界面（模块安装）也用这一份规则，保证「装得进去的一定能被加载」。
     */
    public static final String APK_PATTERN = "[A-Za-z0-9][A-Za-z0-9_.-]*\\.apk";

    private XposedConfigParser() {
    }

    /**
     * 从默认路径（{@link XposedPaths#configFile()}）读取。
     */
    public static XposedConfig load() {
        return load(XposedPaths.configFile());
    }

    /**
     * 从指定文件读取。文件不存在 → {@link XposedConfig#empty()}。
     */
    public static XposedConfig load(File file) {
        if (file == null || !file.isFile()) {
            XposedLog.i(XposedLog.CONFIG + "配置文件不存在 " + file + "，Xposed 不启用");
            return XposedConfig.empty();
        }
        String text;
        try {
            text = readText(file);
        } catch (IOException e) {
            XposedLog.e(XposedLog.CONFIG + "读取失败 " + file + "（"
                    + XposedLog.describe(e) + "）", e);
            return XposedConfig.empty();
        }
        return parse(text, file);
    }

    /**
     * 解析 JSON 文本。
     *
     * @param text   配置文件内容
     * @param source 仅用于日志与 {@link XposedConfig#getSource()}，可为 null
     */
    public static XposedConfig parse(String text, File source) {
        if (text == null || text.trim().isEmpty()) {
            XposedLog.w(XposedLog.CONFIG + "配置内容为空 " + source);
            return XposedConfig.empty();
        }
        JSONObject json;
        try {
            json = new JSONObject(text);
        } catch (JSONException e) {
            // 把出错位置也打出来：手写配置最常见的是多/少一个逗号
            XposedLog.e(XposedLog.CONFIG + "不是合法 JSON " + source + "（"
                    + XposedLog.describe(e) + "）", e);
            return XposedConfig.empty();
        }

        // apiVersion 缺省按 1 处理：手写的配置里经常懒得写这一行。
        int apiVersion = json.optInt("apiVersion", XposedConfig.API_VERSION);
        if (apiVersion != XposedConfig.API_VERSION) {
            XposedLog.e(XposedLog.CONFIG + "不支持的 apiVersion " + apiVersion
                    + "（期望 " + XposedConfig.API_VERSION + "），整份配置忽略 " + source);
            return XposedConfig.empty();
        }

        // 总开关缺省为 true：写了 modules 就说明想启用。
        boolean enabled = json.optBoolean("enabled", true);

        List<XposedModuleConfig> modules = new ArrayList<>();
        JSONArray array = json.optJSONArray("modules");
        if (array == null) {
            XposedLog.w(XposedLog.CONFIG + "没有 \"modules\" 数组 " + source);
        } else {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    XposedLog.w(XposedLog.CONFIG + "modules[" + i + "] 不是对象，跳过");
                    continue;
                }
                XposedModuleConfig module = parseModule(item, i);
                if (module != null) {
                    if (containsId(modules, module.getId())) {
                        XposedLog.w(XposedLog.CONFIG + "重复的模块 id " + module.getId()
                                + "（只保留第一个），modules[" + i + "] 跳过");
                        continue;
                    }
                    modules.add(module);
                }
            }
        }

        XposedConfig config = new XposedConfig(apiVersion, enabled, modules, source);
        // XposedLog.i(XposedLog.CONFIG + "已读取 " + source + "：启用=" + enabled
        //         + "，有效模块 " + modules.size() + " 个");
        // for (XposedModuleConfig module : modules) {
        //     XposedLog.i(XposedLog.CONFIG + "  - " + module.getId()
        //             + " apk=" + module.getApkName()
        //             + " enabled=" + module.isEnabled()
        //             + " scope=" + module.getScope());
        // }
        return config;
    }

    private static XposedModuleConfig parseModule(JSONObject item, int index) {
        String id = item.optString("id", "").trim();
        if (id.isEmpty() || !id.matches(ID_PATTERN)) {
            XposedLog.w(XposedLog.CONFIG + "modules[" + index
                    + "] 的 \"id\" 缺失或非法（要求 " + ID_PATTERN + "），跳过：" + id);
            return null;
        }
        // apk 缺省是 <id>.apk，与用户要求的「<plugin-data>/xxx.apk」布局一致。
        String apkName = item.optString("apk", "").trim();
        if (apkName.isEmpty()) {
            apkName = id + ".apk";
        }
        if (!apkName.matches(APK_PATTERN)) {
            XposedLog.w(XposedLog.CONFIG + "模块 " + id + " 的 \"apk\" 名字非法（要求 "
                    + APK_PATTERN + "，且不能带路径），跳过：" + apkName);
            return null;
        }
        boolean enabled = item.optBoolean("enabled", true);
        XposedScope scope = parseScope(item.optJSONObject("scope"), id);
        return new XposedModuleConfig(id, apkName, enabled, scope);
    }

    /**
     * scope 有以下写法，全部等价：
     * <ul>
     *   <li>缺省 / {@code null} —— 全部应用全部进程；</li>
     *   <li>{@code "scope": "all"} —— 同上；</li>
     *   <li>{@code "scope": {"all": true}} —— 同上；</li>
     *   <li>{@code "scope": {"packages": [...], "processes": [...]}} —— 按两维约束。</li>
     * </ul>
     */
    private static XposedScope parseScope(JSONObject scope, String moduleId) {
        if (scope == null) {
            return XposedScope.ALL;
        }
        if (scope.optBoolean("all", false)) {
            return XposedScope.ALL;
        }
        List<String> packages = readStringList(scope.optJSONArray("packages"), moduleId, "packages");
        List<String> processes = readStringList(scope.optJSONArray("processes"), moduleId, "processes");
        if (packages.isEmpty() && processes.isEmpty()) {
            XposedLog.w(XposedLog.CONFIG + "模块 " + moduleId
                    + " 的 scope 两个列表都为空，按「全部应用」处理");
            return XposedScope.ALL;
        }
        return new XposedScope(false, packages, processes);
    }

    private static List<String> readStringList(JSONArray array, String moduleId, String key) {
        List<String> values = new ArrayList<>();
        if (array == null) {
            return values;
        }
        for (int i = 0; i < array.length(); i++) {
            Object value = array.opt(i);
            if (!(value instanceof String)) {
                XposedLog.w(XposedLog.CONFIG + "模块 " + moduleId + " 的 " + key
                        + "[" + i + "] 不是字符串，跳过");
                continue;
            }
            String text = ((String) value).trim();
            if (text.isEmpty()) {
                continue;
            }
            values.add(text);
        }
        return values;
    }

    private static boolean containsId(List<XposedModuleConfig> modules, String id) {
        for (XposedModuleConfig module : modules) {
            if (module.getId().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static String readText(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_CONFIG_BYTES) {
                    throw new IOException("xposed config exceeds " + MAX_CONFIG_BYTES + " bytes");
                }
                output.write(buffer, 0, read);
            }
            // Android 上 UTF-8 一定存在；显式写死避免不同 ROM 的默认编码差异。
            return output.toString(Charset.forName("UTF-8").name())
                    .replace("\uFEFF", "");  // 去掉 Windows 记事本写的 BOM
        }
    }
}
