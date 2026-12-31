package de.robv.android.xposed;

import android.content.SharedPreferences;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import com.blackbox.plugin.xposed.XposedLog;
import com.blackbox.plugin.xposed.XposedPaths;

/**
 * 只读的 {@link SharedPreferences}，用于在<b>目标应用进程</b>里读模块自己的配置。
 *
 * <p>Xposed 模块的典型做法是：UI 进程把设置写进模块自己的 SharedPreferences，
 * 目标应用进程里模块没有 Context，只能用这个类直接读 XML 文件。真实 Xposed 靠
 * {@code initZygote} 里的 root/shell 通道读别的应用数据；本框架里模块与宿主同 uid，
 * 直接按文件路径读即可，因此这里的实现比官方版简单得多。</p>
 *
 * <p>查找顺序（第一个存在的文件生效）：</p>
 * <ol>
 *   <li>{@code <virtual>/cache/xposed/prefs/<prefFileName>.xml}
 *       —— 由 {@code pushPrefs(String, File)} 从模块 UI 侧推过来的副本；</li>
 *   <li>{@code <virtual>/data/data/<packageName>/shared_prefs/<prefFileName>.xml}
 *       —— 模块自己作为访客应用安装时的真实配置（大多数情况直接命中这个）。</li>
 * </ol>
 *
 * <p>只读：{@code edit()} 返回的 Editor 的 {@code commit/apply} 一律返回 false 且不落盘，
 * 与真实 Xposed 一致（目标进程里改配置是没有意义的）。</p>
 */
public final class XSharedPreferences implements SharedPreferences {

    private static final String TAG = "XSharedPreferences";

    private final String packageName;
    private final String prefFileName;
    private final File file;
    private final Map<String, Object> values = new HashMap<>();
    private boolean loaded;

    /**
     * 用默认 preferences 文件名：{@code <packageName>_preferences}。
     */
    public XSharedPreferences(String packageName) {
        this(packageName, packageName + "_preferences");
    }

    /**
     * @param packageName  模块自己的包名（它在框架里作为访客安装时的包名）
     * @param prefFileName {@code SharedPreferences} 的文件名，不带 {@code .xml}
     */
    public XSharedPreferences(String packageName, String prefFileName) {
        this.packageName = packageName;
        this.prefFileName = prefFileName;
        this.file = resolveFile(packageName, prefFileName);
        reload();
    }

    /** 直接指定 XML 文件（调试 / 自带配置时用）。 */
    public XSharedPreferences(File prefFile) {
        this.packageName = null;
        this.prefFileName = prefFile == null ? null : prefFile.getName();
        this.file = prefFile;
        reload();
    }

    /**
     * 计算 XML 的落点，并返回第一个存在的那个（都不存在时返回预推目录里的路径，
     * 便于日志里看出找过哪里）。
     *
     * <p>模块作为访客安装时，它的 shared_prefs 落在虚拟树的
     * {@code <virtual>/data/user/<userId>/<pkg>/shared_prefs/} 下。这里<b>不依赖
     * box-client</b>（依赖方向是 client → box-xposed，反过来会成环），所以直接扫
     * {@code data/user/} 下的所有 userId 目录找这个包 —— 一个模块通常只装在一个
     * 用户下，多用户时取第一个命中的（排序保证结果稳定）。</p>
     */
    private static File resolveFile(String packageName, String prefFileName) {
        File pushed = new File(XposedPaths.prefsDir(), prefFileName + ".xml");
        if (pushed.isFile()) {
            return pushed;
        }
        File virtualRoot = com.blackbox.plugin.xposed.XposedPaths.virtualRoot();
        if (virtualRoot == null) {
            return pushed;
        }
        File userRoot = new File(virtualRoot, "data/user");
        File[] users = userRoot.listFiles();
        if (users != null) {
            java.util.Arrays.sort(users, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            for (File user : users) {
                File candidate = new File(new File(new File(user, packageName), "shared_prefs"),
                        prefFileName + ".xml");
                if (candidate.isFile()) {
                    return candidate;
                }
            }
        }
        return pushed;
    }

    public File getFile() {
        return file;
    }

    /**
     * 从磁盘重新加载。模块改了配置后可以主动调一次。
     */
    public synchronized void reload() {
        values.clear();
        loaded = false;
        if (file == null || !file.isFile()) {
            XposedLog.d(TAG + ": no prefs file at " + file);
            loaded = true;
            return;
        }
        byte[] bytes;
        try {
            bytes = readAll(file);
        } catch (IOException e) {
            XposedLog.e(TAG + ": unable to read " + file, e);
            loaded = true;
            return;
        }
        try {
            parseXml(bytes);
            loaded = true;
            XposedLog.d(TAG + ": loaded " + values.size() + " value(s) from " + file);
        } catch (Exception e) {
            XposedLog.e(TAG + ": unable to parse " + file, e);
            loaded = true;
        }
    }

    /**
     * Android 的 SharedPreferences XML 格式：
     * <pre>
     * &lt;map&gt;
     *   &lt;string name="k"&gt;v&lt;/string&gt;
     *   &lt;int name="i" value="1" /&gt;
     *   &lt;boolean name="b" value="true" /&gt;
     *   &lt;stringSet name="s"&gt;&lt;string&gt;a&lt;/string&gt;...&lt;/stringSet&gt;
     * &lt;/map&gt;
     * </pre>
     */
    private void parseXml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        // 关掉外部实体，配置来自外部文件
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document document;
        try (InputStream input = new ByteArrayInputStream(bytes)) {
            document = builder.parse(input);
        }
        Element root = document.getDocumentElement();
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element element = (Element) node;
            String name = element.getAttribute("name");
            if (name == null || name.isEmpty()) {
                continue;
            }
            String tag = element.getTagName();
            if ("string".equals(tag)) {
                values.put(name, textOf(element));
            } else if ("int".equals(tag)) {
                values.put(name, Integer.parseInt(element.getAttribute("value")));
            } else if ("long".equals(tag)) {
                values.put(name, Long.parseLong(element.getAttribute("value")));
            } else if ("float".equals(tag)) {
                values.put(name, Float.parseFloat(element.getAttribute("value")));
            } else if ("boolean".equals(tag)) {
                values.put(name, Boolean.parseBoolean(element.getAttribute("value")));
            } else if ("stringSet".equals(tag)) {
                Set<String> set = new HashSet<>();
                NodeList items = element.getChildNodes();
                for (int j = 0; j < items.getLength(); j++) {
                    Node item = items.item(j);
                    if (item.getNodeType() == Node.ELEMENT_NODE && "string".equals(item.getNodeName())) {
                        set.add(textOf((Element) item));
                    }
                }
                values.put(name, set);
            }
            // 其它类型（如 <set>）忽略：模块不该在配置里存它们
        }
    }

    private static String textOf(Element element) {
        String text = element.getTextContent();
        return text == null ? "" : text;
    }

    private static byte[] readAll(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    // ---------------------------------------------------------------------
    // SharedPreferences
    // ---------------------------------------------------------------------

    @Override
    public synchronized Map<String, ?> getAll() {
        ensureLoaded();
        return new HashMap<>(values);
    }

    @Override
    public synchronized String getString(String key, String defValue) {
        ensureLoaded();
        Object value = values.get(key);
        return value instanceof String ? (String) value : defValue;
    }

    @SuppressWarnings("unchecked")
    @Override
    public synchronized Set<String> getStringSet(String key, Set<String> defValues) {
        ensureLoaded();
        Object value = values.get(key);
        if (value instanceof Set) {
            return new HashSet<>((Set<String>) value);
        }
        return defValues;
    }

    @Override
    public synchronized int getInt(String key, int defValue) {
        ensureLoaded();
        Object value = values.get(key);
        return value instanceof Integer ? (Integer) value : defValue;
    }

    @Override
    public synchronized long getLong(String key, long defValue) {
        ensureLoaded();
        Object value = values.get(key);
        return value instanceof Long ? (Long) value : defValue;
    }

    @Override
    public synchronized float getFloat(String key, float defValue) {
        ensureLoaded();
        Object value = values.get(key);
        return value instanceof Float ? (Float) value : defValue;
    }

    @Override
    public synchronized boolean getBoolean(String key, boolean defValue) {
        ensureLoaded();
        Object value = values.get(key);
        return value instanceof Boolean ? (Boolean) value : defValue;
    }

    @Override
    public synchronized boolean contains(String key) {
        ensureLoaded();
        return values.containsKey(key);
    }

    @Override
    public Editor edit() {
        return new Editor() {
            @Override
            public Editor putString(String key, String value) {
                return this;
            }

            @Override
            public Editor putStringSet(String key, Set<String> values) {
                return this;
            }

            @Override
            public Editor putInt(String key, int value) {
                return this;
            }

            @Override
            public Editor putLong(String key, long value) {
                return this;
            }

            @Override
            public Editor putFloat(String key, float value) {
                return this;
            }

            @Override
            public Editor putBoolean(String key, boolean value) {
                return this;
            }

            @Override
            public Editor remove(String key) {
                return this;
            }

            @Override
            public Editor clear() {
                return this;
            }

            @Override
            public boolean commit() {
                // 只读：与真实 Xposed 一致，目标进程里写配置没有意义
                return false;
            }

            @Override
            public void apply() {
                // 只读
            }
        };
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        // 只读快照，不支持监听
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        // 只读快照，不支持监听
    }

    private void ensureLoaded() {
        if (!loaded) {
            reload();
        }
    }
}
