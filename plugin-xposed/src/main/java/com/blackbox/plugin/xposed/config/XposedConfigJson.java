package com.blackbox.plugin.xposed.config;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import com.blackbox.plugin.xposed.XposedLog;

/**
 * 对 {@code config.json} 的<b>原样读写</b>，供管理界面（安装 / 启用停用 / 删除）使用。
 *
 * <p>与 {@link XposedConfigParser} 的分工：解析器是运行期用的，只关心「能不能用」，
 * 容错到「坏一条就跳一条」；本类是<b>编辑</b>用的，必须保住文件里所有它看不懂的字段
 * ——用户可能手写了注释性字段或我们以后新增的字段，管理界面一次开关不能把它们抹掉。
 * 所以这里全程在 {@link JSONObject} 上原地改，只动 {@code modules[]} 里对应的那一项。</p>
 *
 * <p>写盘是原子的：先写 {@code config.json.tmp} 再 {@code renameTo} 覆盖，避免访客进程
 * 在写到一半时读到半个 JSON（那样整份配置会失效）。</p>
 */
public final class XposedConfigJson {

    private static final String TEMP_SUFFIX = ".tmp";
    private static final int MAX_CONFIG_BYTES = 256 * 1024;

    /** 各层的键顺序：写盘时已知键按这个顺序输出，其余键排在后面，保证 diff 稳定。 */
    private static final List<String> ROOT_KEY_ORDER =
            Arrays.asList("apiVersion", "enabled", "modules");
    private static final List<String> MODULE_KEY_ORDER =
            Arrays.asList("id", "apk", "enabled", "scope");
    private static final List<String> SCOPE_KEY_ORDER =
            Arrays.asList("all", "packages", "processes");

    private XposedConfigJson() {
    }

    /**
     * 读取配置为可编辑的 JSON 树。文件不存在时返回一份默认配置（不落盘）。
     *
     * @throws IOException 文件存在但不是合法 JSON 对象 —— 此时<b>不能</b>当成空配置继续，
     *                     否则下一次保存会把用户原来的内容整个覆盖掉
     */
    public static JSONObject read(File file) throws IOException {
        if (file == null || !file.isFile()) {
            return newDefault();
        }
        String text;
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_CONFIG_BYTES) {
                    throw new IOException("config.json 超过 " + MAX_CONFIG_BYTES + " 字节");
                }
                output.write(buffer, 0, read);
            }
            text = output.toString(Charset.forName("UTF-8").name());
        }
        text = text.replace("\uFEFF", "").trim();
        if (text.isEmpty()) {
            return newDefault();
        }
        try {
            JSONObject root = new JSONObject(text);
            if (!root.has("modules")) {
                root.put("modules", new JSONArray());
            }
            if (!root.has("apiVersion")) {
                root.put("apiVersion", 1);
            }
            if (!root.has("enabled")) {
                root.put("enabled", true);
            }
            return root;
        } catch (JSONException e) {
            throw new IOException("config.json 不是合法 JSON，请先手工修复：" + e.getMessage(), e);
        }
    }

    /** 一份默认配置：apiVersion 1、总开关打开、没有模块。 */
    public static JSONObject newDefault() {
        JSONObject root = new JSONObject();
        try {
            root.put("apiVersion", 1);
            root.put("enabled", true);
            root.put("modules", new JSONArray());
        } catch (JSONException ignored) {
            // put 只在 key 为 null 时抛，字面量不可能命中
        }
        return root;
    }

    /**
     * 原子写盘（先写临时文件再改名）。
     */
    public static void write(File file, JSONObject root) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建目录 " + parent);
        }
        File temporary = new File(file.getAbsolutePath() + TEMP_SUFFIX);
        byte[] bytes = toPrettyString(root).getBytes(Charset.forName("UTF-8"));
        // 写失败必须中止：把写了一半的临时文件改名到 config.json 会让整份配置失效。
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(bytes);
            output.flush();
        } catch (IOException e) {
            temporary.delete();
            throw e;
        }
        // fsync 单独做：部分文件系统不支持，失败只打日志、不能中止（内容已经写完）
        try (FileOutputStream output = new FileOutputStream(temporary, true)) {
            output.getFD().sync();
        } catch (IOException e) {
            XposedLog.w("config.json fsync failed: " + e);
        }
        if (!temporary.renameTo(file)) {
            // 某些实现下目标已存在时 rename 会失败，删掉再试一次
            file.delete();
            if (!temporary.renameTo(file)) {
                throw new IOException("无法写入 " + file);
            }
        }
    }

    /**
     * 生成稳定缩进的 JSON 文本。
     *
     * <p>不用 {@code JSONObject.toString(2)}：Android 的 JSONObject 底层是 HashMap，
     * 键顺序每次进程都可能不同，手写配置文件会每次都被打乱，diff 完全没法看。
     * 这里对已知键用固定顺序、未知键排在后面。</p>
     */
    public static String toPrettyString(JSONObject root) {
        StringBuilder builder = new StringBuilder(512);
        writeValue(builder, root, 0, ROOT_KEY_ORDER);
        builder.append('\n');
        return builder.toString();
    }

    private static void writeValue(StringBuilder out, Object value, int indent, List<String> keyOrder) {
        if (value == null || value == JSONObject.NULL) {
            out.append("null");
        } else if (value instanceof JSONObject) {
            writeObject(out, (JSONObject) value, indent, keyOrder);
        } else if (value instanceof JSONArray) {
            writeArray(out, (JSONArray) value, indent);
        } else if (value instanceof String) {
            out.append(JSONObject.quote((String) value));
        } else if (value instanceof Boolean || value instanceof Number) {
            out.append(value.toString());
        } else {
            // 理论上不会出现；按字符串兜底，保证输出仍是合法 JSON
            out.append(JSONObject.quote(value.toString()));
        }
    }

    private static void writeObject(StringBuilder out, JSONObject object, int indent, List<String> keyOrder) {
        if (object.length() == 0) {
            out.append("{}");
            return;
        }
        out.append("{\n");
        int propertyIndent = indent + 2;
        boolean first = true;
        if (keyOrder != null) {
            for (String key : keyOrder) {
                if (!object.has(key)) {
                    continue;
                }
                first = writeProperty(out, object, key, propertyIndent, first);
            }
        }
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (keyOrder != null && keyOrder.contains(key)) {
                continue;
            }
            first = writeProperty(out, object, key, propertyIndent, first);
        }
        indent(out, indent).append('}');
    }

    private static boolean writeProperty(StringBuilder out, JSONObject object, String key,
                                         int propertyIndent, boolean first) {
        if (!first) {
            out.append(",\n");
        }
        indent(out, propertyIndent).append(JSONObject.quote(key)).append(": ");
        writeValue(out, object.opt(key), propertyIndent, orderFor(key));
        return false;
    }

    private static void writeArray(StringBuilder out, JSONArray array, int indent) {
        if (array.length() == 0) {
            out.append("[]");
            return;
        }
        out.append("[\n");
        for (int i = 0; i < array.length(); i++) {
            if (i > 0) {
                out.append(",\n");
            }
            indent(out, indent + 2);
            Object item = array.opt(i);
            writeValue(out, item, indent + 2,
                    item instanceof JSONObject && keyOrderLooksLikeModule((JSONObject) item)
                            ? MODULE_KEY_ORDER : null);
        }
        indent(out, indent).append(']');
    }

    /** 已知容器键 → 该层使用的键顺序；其余层用 {@code null}（保持 JSONObject 自己的顺序）。 */
    private static List<String> orderFor(String key) {
        if ("scope".equals(key)) {
            return SCOPE_KEY_ORDER;
        }
        return null;
    }

    /**
     * {@code modules[]} 的元素优先按模块键顺序写。判据是「有 id 或 apk」，这样
     * 即使用户在 modules 里放了别的对象形状，也只是退回默认顺序，不会写坏。
     */
    private static boolean keyOrderLooksLikeModule(JSONObject object) {
        return object.has("id") || object.has("apk") || object.has("scope");
    }

    private static StringBuilder indent(StringBuilder out, int indent) {
        for (int i = 0; i < indent; i++) {
            out.append(' ');
        }
        return out;
    }
}
