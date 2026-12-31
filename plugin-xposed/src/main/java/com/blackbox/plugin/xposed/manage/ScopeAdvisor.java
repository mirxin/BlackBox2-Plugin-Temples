package com.blackbox.plugin.xposed.manage;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 推测一个模块「应该作用于哪些应用」，供作用域选择界面打「推荐」标签。
 *
 * <p>Xposed 官方协议里模块并不声明作用域，作用域完全由用户在框架里指定。所以这里
 * 用两条可解释的信号来猜，而不是瞎猜：</p>
 *
 * <ol>
 *   <li><b>模块自带的清单</b>：部分模块在 APK 里放了 {@code assets/xposed_scope}，
 *       一行一个包名。有就直接用，这是模块作者自己写下来的意图，最可靠。</li>
 *   <li><b>dex 里的类引用</b>：模块要 hook 某个应用，它的代码里必然出现该应用的类，
 *       例如 {@code Lcom/netease/mc/m4399/MainActivity;}。把 dex 里的类描述符还原成
 *       点分名，与已安装包名做前缀匹配，命中就说明模块直接引用了这个应用的类。</li>
 * </ol>
 *
 * <p>两条都只是<b>建议</b>：界面上的「推荐」只是个标签，默认不会自动勾选，用户仍然
 * 自己决定。误判的代价只是多一个标签，不会改变任何运行期行为。</p>
 *
 * <p>成本：只读 {@code classes.dex} 的前 {@value #MAX_DEX_BYTES} 字节并做一次线性扫描，
 * 在 UI 线程上一次性执行（几十到一两百毫秒），不额外开线程。扫不到就返回空结果。</p>
 */
public final class ScopeAdvisor {

    /** 只读第一个 dex 的前 8MB：模块的目标应用类一定在最常引用的那一批里。 */
    private static final int MAX_DEX_BYTES = 8 * 1024 * 1024;

    /** 声明式清单的路径（非标准，但有几个模块确实这么写）。 */
    private static final String SCOPE_ENTRY = "assets/xposed_scope";

    private static final int MAX_DECLARED_BYTES = 64 * 1024;

    /** 类描述符的长度上限，超过就认为不是类名（防止把大段二进制当成名字）。 */
    private static final int MAX_TYPE_NAME = 256;

    private ScopeAdvisor() {
    }

    /** 推荐结果：包名集合 + 每一项的依据说明。 */
    public static final class Suggestion {

        private final Set<String> packages = new HashSet<>();
        private final Map<String, String> reasons = new HashMap<>();

        public boolean contains(String packageName) {
            return packageName != null && packages.contains(packageName);
        }

        /** 推荐依据（例如「模块引用了 com.x.Y」）；不是推荐项时返回 null。 */
        public String getReason(String packageName) {
            return packageName == null ? null : reasons.get(packageName);
        }

        public boolean isEmpty() {
            return packages.isEmpty();
        }

        private void add(String packageName, String reason) {
            if (packageName == null || packageName.isEmpty()) {
                return;
            }
            if (packages.add(packageName)) {
                reasons.put(packageName, reason);
            }
        }
    }

    /**
     * 计算推荐作用域。推荐结果只会落在 {@code apps} 里的包名上。
     *
     * @param apk  模块 APK
     * @param apps BlackBox 内已安装的应用
     */
    public static Suggestion suggest(File apk, List<VirtualAppScanner.AppEntry> apps) {
        Suggestion suggestion = new Suggestion();
        if (apk == null || !apk.isFile() || apps == null || apps.isEmpty()) {
            return suggestion;
        }
        Set<String> installed = new HashSet<>();
        for (VirtualAppScanner.AppEntry app : apps) {
            installed.add(app.getPackageName());
        }
        ZipFile zipFile = null;
        try {
            zipFile = new ZipFile(apk);
            readDeclaredScope(zipFile, installed, suggestion);
            scanDexReferences(zipFile, installed, suggestion);
        } catch (Throwable t) {
            // 读不了就是没有推荐，绝不影响界面打开
        } finally {
            closeQuietly(zipFile);
        }
        return suggestion;
    }

    // ------------------------------------------------------------------
    // 信号 1：assets/xposed_scope
    // ------------------------------------------------------------------

    private static void readDeclaredScope(ZipFile zipFile, Set<String> installed,
                                          Suggestion suggestion) {
        ZipEntry entry = zipFile.getEntry(SCOPE_ENTRY);
        if (entry == null || entry.isDirectory()) {
            return;
        }
        byte[] content;
        try {
            content = readLimited(zipFile, entry, MAX_DECLARED_BYTES);
        } catch (IOException e) {
            return;
        }
        String text = new String(content, Charset.forName("UTF-8"));
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        for (String line : text.split("\\r?\\n")) {
            String name = line.trim();
            if (name.isEmpty() || name.startsWith("#")) {
                continue;
            }
            int comment = name.indexOf('#');
            if (comment > 0) {
                name = name.substring(0, comment).trim();
            }
            if (installed.contains(name)) {
                suggestion.add(name, "模块在 assets/xposed_scope 里声明");
            }
        }
    }

    // ------------------------------------------------------------------
    // 信号 2：dex 类引用
    // ------------------------------------------------------------------

    private static void scanDexReferences(ZipFile zipFile, Set<String> installed,
                                          Suggestion suggestion) {
        byte[] dex;
        try {
            ZipEntry entry = zipFile.getEntry("classes.dex");
            if (entry == null || entry.isDirectory()) {
                return;
            }
            dex = readLimited(zipFile, entry, MAX_DEX_BYTES);
        } catch (IOException e) {
            return;
        }
        int length = dex.length;
        int index = 0;
        while (index < length) {
            if (dex[index] != 'L') {
                index++;
                continue;
            }
            int end = typeDescriptorEnd(dex, index);
            if (end < 0) {
                index++;
                continue;
            }
            matchPrefixes(dex, index + 1, end, installed, suggestion);
            index = end + 1;
        }
    }

    /**
     * 从 {@code dex[start] == 'L'} 开始读一个 {@code La/b/C;} 形式的类描述符。
     *
     * @return {@code ';'} 的下标；不是合法描述符时返回 -1
     */
    private static int typeDescriptorEnd(byte[] dex, int start) {
        int index = start + 1;
        int segments = 0;
        int segmentStart = index;
        while (index < dex.length) {
            byte value = dex[index];
            if (value == ';') {
                return segments > 0 && index > segmentStart ? index : -1;
            }
            if (value == '/') {
                if (index == segmentStart) {
                    return -1;
                }
                segments++;
                segmentStart = index + 1;
            } else if (!isTypeChar(value)) {
                return -1;
            }
            if (index - start > MAX_TYPE_NAME) {
                return -1;
            }
            index++;
        }
        return -1;
    }

    private static boolean isTypeChar(byte value) {
        if (value >= 'a' && value <= 'z') {
            return true;
        }
        if (value >= 'A' && value <= 'Z') {
            return true;
        }
        if (value >= '0' && value <= '9') {
            return true;
        }
        // '$' 是内部类分隔符，'_' 常见于混淆后的名字
        return value == '$' || value == '_';
    }

    /**
     * 把类描述符逐段退化成包名，与原装包名做集合查找。
     *
     * <p>例如 {@code com/netease/mc/m4399/Foo} → 依次试
     * {@code com.netease.mc.m4399.Foo}、{@code com.netease.mc.m4399}、
     * {@code com.netease.mc}、{@code com} —— 命中哪一层就记哪一层。</p>
     */
    private static void matchPrefixes(byte[] dex, int begin, int end,
                                      Set<String> installed, Suggestion suggestion) {
        StringBuilder name = new StringBuilder(end - begin);
        int index = begin;
        while (index < end && name.length() <= MAX_TYPE_NAME) {
            byte value = dex[index];
            name.append(value == '/' ? '.' : (char) value);
            index++;
        }
        String full = name.toString();
        int cut = full.length();
        while (cut > 0) {
            String candidate = full.substring(0, cut);
            if (installed.contains(candidate)) {
                suggestion.add(candidate, "模块引用了 " + full);
                // 只记最具体的那个，继续往外退只是更宽的父包
                return;
            }
            int dot = candidate.lastIndexOf('.');
            if (dot <= 0) {
                return;
            }
            cut = dot;
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static byte[] readLimited(ZipFile zipFile, ZipEntry entry, int limit)
            throws IOException {
        InputStream input = zipFile.getInputStream(entry);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > limit) {
                    break;
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } finally {
            closeQuietly(input);
        }
    }

    private static void closeQuietly(Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // 关不掉不影响结果
        }
    }
}
