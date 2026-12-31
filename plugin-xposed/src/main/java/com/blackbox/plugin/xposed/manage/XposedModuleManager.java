package com.blackbox.plugin.xposed.manage;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import xin.micro.blackbox.utils.FileUtils;
import com.blackbox.plugin.xposed.XposedLog;
import com.blackbox.plugin.xposed.XposedPaths;
import com.blackbox.plugin.xposed.config.XposedConfigJson;
import com.blackbox.plugin.xposed.config.XposedConfigParser;
import com.blackbox.plugin.xposed.config.XposedScope;

/**
 * Xposed 模块管理：列表 / 安装 / 启用停用 / 删除。
 *
 * <p>宿主 UI（{@code app} 模块的 XposedManagerActivity）直接调这里，不自己碰文件与
 * JSON —— 保证「管理界面写出来的配置」和「运行期解析器读得懂的配置」是同一套规则。</p>
 *
 * <p>持久化只有两处，都在 {@code <virtual>/cache/xposed/} 下：</p>
 * <ul>
 *   <li>{@code config.json} —— 模块清单、启用状态、作用域；</li>
 *   <li>{@code xxx.apk} —— 模块本体，与 config.json 同目录（运行期就按这个路径加载）。</li>
 * </ul>
 *
 * <p><b>启用 / 停用只改 config.json 的 {@code modules[].enabled}</b>，不改 APK 文件名。
 * 这一点与插件系统（靠 {@code <id>.zip.disable} 改名）不同，必须保持一致的是本模块的
 * 配置层：运行期 {@code XposedConfig.resolveFor} 先看 {@code enabled} 再看 scope。</p>
 *
 * <p>所有方法都在主线程调用（UI 直接触发），因此只做本地文件与 JSON 操作，没有跨进程
 * 调用；单个 APK 上限 {@value #MAX_APK_BYTES} 字节，正常模块只有几 MB。</p>
 */
public final class XposedModuleManager {

    /** 单个模块 APK 的体积上限。超过 128MB 的多半是选错了文件（比如整个游戏包）。 */
    public static final long MAX_APK_BYTES = 128L * 1024L * 1024L;

    private static final String KEY_MODULES = "modules";
    private static final String KEY_ID = "id";
    private static final String KEY_APK = "apk";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SCOPE = "scope";
    private static final String KEY_ALL = "all";
    private static final String KEY_PACKAGES = "packages";
    private static final String KEY_PROCESSES = "processes";

    private XposedModuleManager() {
    }

    // ---------------------------------------------------------------------
    // 查询
    // ---------------------------------------------------------------------

    /**
     * 列出配置里的全部模块（含被停用与配置损坏的），按 id 排序。
     *
     * <p>读 {@code config.json} 失败（存在但不是合法 JSON）时抛 {@link IOException}：
     * 管理界面需要把「配置坏了」明确告诉用户，而不是显示成「一个模块都没有」。</p>
     */
    public static List<XposedModuleEntry> getModules() throws IOException {
        return getModules(null);
    }

    /**
     * 同 {@link #getModules()}，但额外读出 APK 的 manifest 元数据（{@code xposedminversion}）。
     *
     * @param context 可为 null；为 null 时 api 版本一栏显示「未声明」
     */
    public static List<XposedModuleEntry> getModules(Context context) throws IOException {
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        JSONArray modules = root.optJSONArray(KEY_MODULES);
        List<XposedModuleEntry> entries = new ArrayList<>();
        if (modules == null) {
            return entries;
        }
        for (int i = 0; i < modules.length(); i++) {
            JSONObject module = modules.optJSONObject(i);
            if (module == null) {
                continue;
            }
            String id = module.optString(KEY_ID, "").trim();
            if (id.isEmpty()) {
                continue;
            }
            String apkName = module.optString(KEY_APK, "").trim();
            if (apkName.isEmpty()) {
                apkName = id + ".apk";
            }
            boolean enabled = module.optBoolean(KEY_ENABLED, true);
            String scopeText = describeScope(module.opt(KEY_SCOPE));
            File apk = XposedPaths.moduleApk(apkName);
            entries.add(buildEntry(context, id, apkName, apk, enabled, scopeText));
        }
        // 不用 List#sort / Comparator.comparing：项目没开 core library desugaring，
        // 这些方法在 minSdk 23 的机器上是 NoSuchMethodError。
        Collections.sort(entries, new Comparator<XposedModuleEntry>() {
            @Override
            public int compare(XposedModuleEntry left, XposedModuleEntry right) {
                return left.getId().compareToIgnoreCase(right.getId());
            }
        });
        return entries;
    }

    private static XposedModuleEntry buildEntry(Context context, String id, String apkName, File apk,
                                                boolean enabled, String scopeText) {
        if (!apk.isFile()) {
            return new XposedModuleEntry(id, apkName, apk, enabled, scopeText,
                    XposedModuleEntry.State.APK_MISSING, "缺少 " + apkName,
                    apiVersionText(context, apk));
        }
        XposedModuleInspector.Result result = XposedModuleInspector.inspect(apk);
        String apiVersion = apiVersionText(context, apk);
        if (!result.isValid()) {
            return new XposedModuleEntry(id, apkName, apk, enabled, scopeText,
                    XposedModuleEntry.State.INVALID, result.getError(), apiVersion);
        }
        return new XposedModuleEntry(id, apkName, apk, enabled, scopeText,
                XposedModuleEntry.State.OK, null, apiVersion);
    }

    /**
     * 读模块 manifest 里的 {@code xposedminversion}，格式化成 {@code "API 82"}。
     * 读不到时返回 null（界面显示「未声明」）。
     */
    private static String apiVersionText(Context context, File apk) {
        if (context == null || apk == null || !apk.isFile()) {
            return null;
        }
        XposedApkMetadata.Info info = XposedApkMetadata.read(context, apk);
        String minVersion = XposedApkMetadata.formatMinVersion(info);
        if (minVersion == null) {
            return null;
        }
        return "API " + minVersion;
    }

    /**
     * 把 config.json 里的 scope 字段翻成可读文本。
     *
     * <p>与 {@link XposedScope} 的语义保持一致：缺省 / {@code "all"} /
     * {@code {"all":true}} / 两个列表都空 都算「全部应用」。</p>
     */
    static String describeScope(Object scopeValue) {
        if (scopeValue == null || scopeValue == JSONObject.NULL) {
            return "全部应用";
        }
        if (scopeValue instanceof String) {
            String text = ((String) scopeValue).trim();
            return "all".equalsIgnoreCase(text) ? "全部应用" : "指定条件（" + text + "）";
        }
        if (!(scopeValue instanceof JSONObject)) {
            return "全部应用";
        }
        JSONObject scope = (JSONObject) scopeValue;
        if (scope.optBoolean(KEY_ALL, false)) {
            return "全部应用";
        }
        int packageCount = countStrings(scope.optJSONArray(KEY_PACKAGES));
        int processCount = countStrings(scope.optJSONArray(KEY_PROCESSES));
        if (packageCount == 0 && processCount == 0) {
            return "全部应用";
        }
        StringBuilder builder = new StringBuilder();
        builder.append(packageCount == 0 ? "全部包" : packageCount + " 个包");
        builder.append(" / ");
        builder.append(processCount == 0 ? "全部进程" : processCount + " 个进程");
        return builder.toString();
    }

    private static int countStrings(JSONArray array) {
        if (array == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < array.length(); i++) {
            Object value = array.opt(i);
            if (value instanceof String && !((String) value).trim().isEmpty()) {
                count++;
            }
        }
        return count;
    }

    /** 配置里是否已有这个 id。 */
    public static boolean contains(String id) throws IOException {
        if (id == null) {
            return false;
        }
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        return findModuleIndex(root, id) >= 0;
    }

    // ---------------------------------------------------------------------
    // 安装 / 删除 / 开关
    // ---------------------------------------------------------------------

    /**
     * 导入一个模块 APK。
     *
     * <p>步骤（任何一步失败都不留下半成品）：</p>
     * <ol>
     *   <li>校验 APK 是合法 Xposed 模块（读 {@code assets/xposed_init}）；</li>
     *   <li>先复制到 {@code <id>.apk.importing}，成功后再改名成 {@code <id>.apk}；</li>
     *   <li>在 {@code config.json} 的 {@code modules[]} 里插入/更新条目（默认启用、
     *       默认作用域「全部应用」，已存在则保留原有 scope 与 enabled）；</li>
     *   <li>最后写 config.json（原子改名）。</li>
     * </ol>
     *
     * <p>复制放在写配置之前：配置里出现一个指向不存在 APK 的条目，运行期会每次启动都
     * 打一条 {@code apk missing} 警告。</p>
     *
     * @param id    模块 id，必须匹配 {@code [A-Za-z][A-Za-z0-9_.-]*}；同时也是 APK 文件名
     * @param input APK 内容流（由调用方打开，本方法负责关闭）
     * @return 导入后的条目
     * @throws IOException 校验或写盘失败；消息可直接展示给用户
     */
    public static XposedModuleEntry importModule(String id, InputStream input) throws IOException {
        String moduleId = id == null ? "" : id.trim();
        if (!moduleId.matches(XposedConfigParser.ID_PATTERN)) {
            throw new IOException("模块 ID 不合法，只允许英文开头 + 字母数字 . _ -：" + id);
        }
        if (input == null) {
            throw new IOException("无法读取所选文件");
        }

        File root = XposedPaths.root();
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("无法创建目录 " + root);
        }

        String apkName = moduleId + ".apk";
        File temporary = new File(root, apkName + ".importing");
        try {
            copyLimited(input, temporary);
        } finally {
            try {
                input.close();
            } catch (IOException ignored) {
                // 调用方的流关不掉不影响结果
            }
        }

        XposedModuleInspector.Result inspection = XposedModuleInspector.inspect(temporary);
        if (!inspection.isValid()) {
            temporary.delete();
            throw new IOException(inspection.getError() == null
                    ? "不是合法的 Xposed 模块" : inspection.getError());
        }

        File destination = new File(root, apkName);
        // 覆盖旧版本：先删掉目标再改名（部分文件系统 rename 不覆盖）
        if (destination.exists() && !destination.delete()) {
            temporary.delete();
            throw new IOException("无法覆盖已有模块 " + apkName);
        }
        if (!temporary.renameTo(destination)) {
            temporary.delete();
            throw new IOException("无法写入 " + apkName);
        }
        // 导入完立刻去掉写位。ART 的 DexFile 拒绝打开可写的 dex
        // （SecurityException: Writable dex file ... is not allowed.），
        // 运行期虽然也会兜一次（XposedModuleLoader.ensureReadableDex），
        // 但在这里做更省事：文件从此不会再被谁写坏，也少一条运行期日志。
        try {
            FileUtils.chmod(destination.getAbsolutePath(), FileUtils.FileMode.MODE_IRUSR
                    | FileUtils.FileMode.MODE_IRGRP | FileUtils.FileMode.MODE_IROTH);
        } catch (Exception e) {
            XposedLog.w("导入后设置只读失败（运行期还会再试）：" + e);
        }

        JSONObject rootJson = XposedConfigJson.read(XposedPaths.configFile());
        JSONArray modules = rootJson.optJSONArray(KEY_MODULES);
        if (modules == null) {
            modules = new JSONArray();
        }
        try {
            int index = findModuleIndex(rootJson, moduleId);
            JSONObject module;
            if (index >= 0) {
                // 覆盖安装：保留用户已经设好的作用域与开关
                module = modules.getJSONObject(index);
                module.put(KEY_APK, apkName);
            } else {
                module = new JSONObject();
                module.put(KEY_ID, moduleId);
                module.put(KEY_APK, apkName);
                module.put(KEY_ENABLED, true);
                module.put(KEY_SCOPE, defaultScope());
                modules.put(module);
            }
            rootJson.put(KEY_MODULES, modules);
            XposedConfigJson.write(XposedPaths.configFile(), rootJson);
        } catch (JSONException e) {
            // 配置写失败时把 APK 一并删掉，避免留下「文件在、配置不在」的孤儿
            destination.delete();
            throw new IOException("写入 config.json 失败：" + e.getMessage(), e);
        }

        XposedLog.i("imported xposed module " + moduleId + " (" + apkName + ", "
                + inspection.getEntries().size() + " entry)");
        return buildEntry(null, moduleId, apkName, destination, true,
                describeScope(defaultScope()));
    }

    /**
     * 启用 / 停用。
     *
     * <p>只改 {@code modules[].enabled}，文件名保持不变。返回写入后的真实状态
     * （配置里没有这个模块时抛异常，而不是静默新建一条）。</p>
     */
    public static boolean setModuleEnabled(String id, boolean enabled) throws IOException {
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        int index = findModuleIndex(root, id);
        if (index < 0) {
            throw new IOException("配置里没有这个模块：" + id);
        }
        try {
            JSONArray modules = root.getJSONArray(KEY_MODULES);
            JSONObject module = modules.getJSONObject(index);
            module.put(KEY_ENABLED, enabled);
            root.put(KEY_MODULES, modules);
        } catch (JSONException e) {
            throw new IOException("无法修改模块状态：" + e.getMessage(), e);
        }
        XposedConfigJson.write(XposedPaths.configFile(), root);
        XposedLog.i("xposed module " + id + (enabled ? " enabled" : " disabled"));
        return enabled;
    }

    /**
     * 删除模块：从 {@code modules[]} 移除条目，并删掉它的 APK。
     *
     * <p>顺手清理 {@code lib/<id>/} 与 {@code odex/<id>/}：不清理的话重装同名模块可能
     * 命中旧的 dex 优化产物或旧的 so。</p>
     *
     * @return 被删掉的 APK 文件名
     */
    public static String removeModule(String id) throws IOException {
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        int index = findModuleIndex(root, id);
        String apkName = id + ".apk";
        if (index >= 0) {
            try {
                JSONArray modules = root.getJSONArray(KEY_MODULES);
                JSONObject module = modules.getJSONObject(index);
                String configuredApk = module.optString(KEY_APK, "").trim();
                if (!configuredApk.isEmpty()) {
                    apkName = configuredApk;
                }
                modules.remove(index);
                root.put(KEY_MODULES, modules);
            } catch (JSONException e) {
                throw new IOException("无法修改 config.json：" + e.getMessage(), e);
            }
            XposedConfigJson.write(XposedPaths.configFile(), root);
        } else {
            // 配置里没有，但文件可能在（例如用户手工放进来的）：照样按 id 删
            XposedLog.w("remove xposed module " + id + ": not in config, deleting files only");
        }

        File apk = XposedPaths.moduleApk(apkName);
        if (apk.exists() && !apk.delete()) {
            throw new IOException("无法删除 " + apk.getName());
        }
        FileUtils.deleteDir(XposedPaths.nativeDir(id));
        FileUtils.deleteDir(XposedPaths.odexDir(id));
        FileUtils.deleteDir(XposedPaths.dexCopyDir(id));
        XposedLog.i("removed xposed module " + id + " (" + apkName + ")");
        return apkName;
    }

    /**
     * 设置模块作用域。
     *
     * <p>{@code packages} / {@code processes} 为 null 或空表示该维度不限制；
     * 两者都空时写成 {@code "scope": "all"}，与手写配置的等价写法一致。</p>
     */
    public static void setModuleScope(String id, List<String> packages, List<String> processes)
            throws IOException {
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        int index = findModuleIndex(root, id);
        if (index < 0) {
            throw new IOException("配置里没有这个模块：" + id);
        }
        try {
            JSONArray modules = root.getJSONArray(KEY_MODULES);
            JSONObject module = modules.getJSONObject(index);
            boolean noPackages = packages == null || packages.isEmpty();
            boolean noProcesses = processes == null || processes.isEmpty();
            if (noPackages && noProcesses) {
                module.put(KEY_SCOPE, "all");
            } else {
                JSONObject scope = new JSONObject();
                if (!noPackages) {
                    scope.put(KEY_PACKAGES, toJsonArray(packages));
                }
                if (!noProcesses) {
                    scope.put(KEY_PROCESSES, toJsonArray(processes));
                }
                module.put(KEY_SCOPE, scope);
            }
            root.put(KEY_MODULES, modules);
        } catch (JSONException e) {
            throw new IOException("无法修改作用域：" + e.getMessage(), e);
        }
        XposedConfigJson.write(XposedPaths.configFile(), root);
    }

    // ---------------------------------------------------------------------
    // 内部
    // ---------------------------------------------------------------------

    /** 找到 {@code modules[]} 里 id 匹配的下标；没有返回 -1。 */
    private static int findModuleIndex(JSONObject root, String id) {
        if (root == null || id == null) {
            return -1;
        }
        JSONArray modules = root.optJSONArray(KEY_MODULES);
        if (modules == null) {
            return -1;
        }
        for (int i = 0; i < modules.length(); i++) {
            JSONObject module = modules.optJSONObject(i);
            if (module == null) {
                continue;
            }
            String candidate = module.optString(KEY_ID, "").trim();
            if (candidate.equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private static JSONObject defaultScope() {
        JSONObject scope = new JSONObject();
        try {
            scope.put(KEY_ALL, true);
        } catch (JSONException ignored) {
            // 字面量键不会抛
        }
        return scope;
    }

    private static JSONArray toJsonArray(List<String> values) throws JSONException {
        JSONArray array = new JSONArray();
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                array.put(value.trim());
            }
        }
        return array;
    }

    private static void copyLimited(InputStream input, File target) throws IOException {
        try (FileOutputStream output = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_APK_BYTES) {
                    throw new IOException("模块文件超过 " + (MAX_APK_BYTES / 1024 / 1024) + "MB");
                }
                output.write(buffer, 0, read);
            }
            output.flush();
        } catch (IOException e) {
            target.delete();
            throw e;
        }
    }

    /** 由 APK 文件名推导默认的模块 id（去掉扩展名、把不合法字符换成下划线）。 */
    public static String deriveId(String fileName) {
        if (fileName == null) {
            return null;
        }
        String name = fileName;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (name.isEmpty()) {
            return null;
        }
        if (!Character.isLetter(name.charAt(0))) {
            // 必须以英文字母开头：加个前缀而不是丢弃
            name = "mod_" + name;
        }
        return name.toLowerCase(Locale.ROOT);
    }

    /** 供调用方复用的作用域可读文本（避免 UI 重复实现一遍规则）。 */
    public static String scopeDescription(String id) throws IOException {
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        int index = findModuleIndex(root, id);
        if (index < 0) {
            return "未知";
        }
        JSONArray modules = root.optJSONArray(KEY_MODULES);
        JSONObject module = modules == null ? null : modules.optJSONObject(index);
        return module == null ? "全部应用" : describeScope(module.opt(KEY_SCOPE));
    }

    /**
     * 取模块当前的 {@code scope.packages}（原样，不做通配展开）。
     *
     * <p>返回可变列表，调用方可以随便改；配置里没有这个模块、或 scope 是
     * {@code "all"} / 缺省时返回空列表（= 不限制包名）。</p>
     */
    public static List<String> getScopePackages(String id) throws IOException {
        return readScopeList(id, KEY_PACKAGES);
    }

    /** 取模块当前的 {@code scope.processes}，语义同 {@link #getScopePackages(String)}。 */
    public static List<String> getScopeProcesses(String id) throws IOException {
        return readScopeList(id, KEY_PROCESSES);
    }

    private static List<String> readScopeList(String id, String key) throws IOException {
        List<String> values = new ArrayList<>();
        JSONObject root = XposedConfigJson.read(XposedPaths.configFile());
        int index = findModuleIndex(root, id);
        if (index < 0) {
            return values;
        }
        JSONArray modules = root.optJSONArray(KEY_MODULES);
        JSONObject module = modules == null ? null : modules.optJSONObject(index);
        if (module == null) {
            return values;
        }
        Object scopeValue = module.opt(KEY_SCOPE);
        if (!(scopeValue instanceof JSONObject)) {
            // "all" / 缺省 / 其它写法：没有列表可读
            return values;
        }
        JSONArray array = ((JSONObject) scopeValue).optJSONArray(key);
        if (array == null) {
            return values;
        }
        for (int i = 0; i < array.length(); i++) {
            Object value = array.opt(i);
            if (value instanceof String && !((String) value).trim().isEmpty()) {
                values.add(((String) value).trim());
            }
        }
        return values;
    }
}
