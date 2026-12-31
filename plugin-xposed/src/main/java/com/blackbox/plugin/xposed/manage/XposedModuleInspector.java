package com.blackbox.plugin.xposed.manage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.blackbox.plugin.xposed.manage.XposedModuleEntry.State;

/**
 * 只读地检查一个 APK「是不是合法 Xposed 模块」。
 *
 * <p>判据只有一条：{@code assets/xposed_init} 存在且至少有一行非注释的类名。
 * 这正是运行期装载层的判据（{@code XposedModuleLoader} 读同一个文件），
 * 所以「导入时通过 = 启动时能被打上」。</p>
 *
 * <p>同时确认 {@code classes.dex} 存在：没有 dex 的模块入口类一定加载不起来，属于
 * 硬失败。至于 APK 里带了哪些 native 库，只影响运行期，不参与判定，也不在界面上
 * 展示。</p>
 *
 * <p>刻意<b>不</b>校验类是否存在：那需要 DexClassLoader + 实例化，导入阶段做太重，
 * 而且模块的父类可能依赖宿主版本。类名写错的话运行期日志会明确报
 * {@code unable to instantiate entry}。</p>
 */
public final class XposedModuleInspector {

    private static final String INIT_ENTRY = "assets/xposed_init";
    private static final String INIT_ENTRY_ALT = "assets/xposed_init.txt";
    private static final String CLASSES_DEX = "classes.dex";
    private static final int MAX_INIT_BYTES = 64 * 1024;

    private XposedModuleInspector() {
    }

    /** 检查结果：入口类名列表与失败原因。 */
    public static final class Result {
        private final List<String> entries;
        private final String error;

        Result(List<String> entries, String error) {
            this.entries = entries;
            this.error = error;
        }

        /** 是否合法（能读出至少一个入口）。 */
        public boolean isValid() {
            return error == null && !entries.isEmpty();
        }

        public List<String> getEntries() {
            return entries;
        }

        /** 不合法时的原因（合法时为 null）。 */
        public String getError() {
            return error;
        }
    }

    /**
     * 检查 APK。
     *
     * @param apk 待检查文件；为 null 或不存在时返回失败结果而不是抛异常
     */
    public static Result inspect(File apk) {
        List<String> entries = new ArrayList<>();
        if (apk == null || !apk.isFile()) {
            return new Result(entries, "文件不存在");
        }
        try (ZipFile zipFile = new ZipFile(apk)) {
            boolean hasClassesDex = hasEntry(zipFile, CLASSES_DEX);

            ZipEntry entry = zipFile.getEntry(INIT_ENTRY);
            if (entry == null) {
                entry = zipFile.getEntry(INIT_ENTRY_ALT);
            }
            if (entry == null || entry.isDirectory()) {
                return new Result(entries, "不是 Xposed 模块：缺少 " + INIT_ENTRY);
            }
            byte[] content = readEntry(zipFile, entry);
            for (String line : new String(content, Charset.forName("UTF-8")).split("\\r?\\n")) {
                String name = line.trim();
                if (name.isEmpty() || name.startsWith("#")) {
                    continue;
                }
                if (!entries.contains(name)) {
                    entries.add(name);
                }
            }
            if (entries.isEmpty()) {
                return new Result(entries, INIT_ENTRY + " 里没有任何入口类名");
            }
            if (!hasClassesDex) {
                return new Result(entries, "缺少 classes.dex，入口类无法加载");
            }
            return new Result(entries, null);
        } catch (IOException e) {
            return new Result(entries, "无法读取 APK：" + e.getMessage());
        }
    }

    /** 供列表展示：把检查结果映射成 {@link State}。 */
    public static State stateOf(Result result) {
        return result != null && result.isValid() ? State.OK : State.INVALID;
    }

    private static boolean hasEntry(ZipFile zipFile, String name) {
        Enumeration<? extends ZipEntry> all = zipFile.entries();
        while (all.hasMoreElements()) {
            ZipEntry candidate = all.nextElement();
            if (!candidate.isDirectory() && name.equals(candidate.getName())) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readEntry(ZipFile zipFile, ZipEntry entry) throws IOException {
        try (InputStream input = zipFile.getInputStream(entry)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_INIT_BYTES) {
                    throw new IOException(entry.getName() + " 超过 " + MAX_INIT_BYTES + " 字节");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }
}
