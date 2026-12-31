package com.blackbox.plugin.xposed.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一个模块的作用域：决定「这个模块要不要在某个访客进程里加载」。
 *
 * <p>语义按「访客包名 + 访客进程名」两维匹配，与真实 Xposed 的「按包勾选」相比多了
 * 进程维度 —— 框架里一个访客应用会起多个进程（如 QQ 的 {@code :MSF}），
 * 有些模块只应该进主进程。</p>
 *
 * <p>匹配规则（{@link #matches(String, String)}）：</p>
 * <ol>
 *   <li>{@link #all} 为真 → 直接命中，忽略包名 / 进程名列表；</li>
 *   <li>包名列表非空时，访客包名必须命中其中之一；包名列表为空 → 视为「任意包名」；</li>
 *   <li>进程名列表非空时，访客进程名必须命中其中之一；进程名列表为空 → 视为「任意进程」。</li>
 * </ol>
 *
 * <p>两个列表的每一项支持三种写法：</p>
 * <ul>
 *   <li>{@code com.example.app} —— 精确匹配；</li>
 *   <li>{@code com.example.*} —— 前缀匹配（{@code *} 只允许出现在末尾）；</li>
 *   <li>{@code *} —— 匹配任何值。</li>
 * </ul>
 *
 * <p>进程名既可以写完整进程名（{@code com.example.app:remote}），也可以只写冒号后的
 * 段（{@code :remote} 或 {@code remote}），三种都能命中同一个进程。原因是框架里
 * 进程名不一定带包名前缀（多开时是宿主包名 + 后缀），写死完整名很容易不匹配。</p>
 */
public final class XposedScope {

    /** 等价于「所有包、所有进程」的空作用域。 */
    public static final XposedScope ALL = new XposedScope(true,
            Collections.<String>emptyList(), Collections.<String>emptyList());

    private final boolean all;
    private final List<String> packages;
    private final List<String> processes;

    public XposedScope(boolean all, List<String> packages, List<String> processes) {
        this.all = all;
        this.packages = packages == null
                ? Collections.<String>emptyList() : new ArrayList<>(packages);
        this.processes = processes == null
                ? Collections.<String>emptyList() : new ArrayList<>(processes);
    }

    public boolean isAll() {
        return all;
    }

    public List<String> getPackages() {
        return Collections.unmodifiableList(packages);
    }

    public List<String> getProcesses() {
        return Collections.unmodifiableList(processes);
    }

    /** 完全没有约束（all，或两个列表都空）。 */
    public boolean isUnconstrained() {
        return all || (packages.isEmpty() && processes.isEmpty());
    }

    /**
     * @param guestPackageName 访客包名，例如 {@code cn.kuwo.player}
     * @param guestProcessName 访客进程名，例如 {@code cn.kuwo.player} 或 {@code cn.kuwo.player:push}
     */
    public boolean matches(String guestPackageName, String guestProcessName) {
        if (all) {
            return true;
        }
        if (!packages.isEmpty() && !matchAny(packages, guestPackageName, false)) {
            return false;
        }
        if (!processes.isEmpty() && !matchAny(processes, guestProcessName, true)) {
            return false;
        }
        return true;
    }

    private static boolean matchAny(List<String> patterns, String value, boolean processName) {
        if (value == null) {
            return false;
        }
        for (String pattern : patterns) {
            if (matchesPattern(pattern, value, processName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesPattern(String rawPattern, String value, boolean processName) {
        if (rawPattern == null) {
            return false;
        }
        String pattern = rawPattern.trim();
        if (pattern.isEmpty()) {
            return false;
        }
        if ("*".equals(pattern)) {
            return true;
        }
        if (pattern.endsWith(".*")) {
            return value.startsWith(pattern.substring(0, pattern.length() - 1));
        }
        if (pattern.equals(value)) {
            return true;
        }
        if (processName) {
            // 允许只写冒号后的段：":remote" / "remote" 都能命中 "pkg:remote"
            String suffix = processSuffix(value);
            if (suffix != null) {
                if (pattern.equals(suffix)) {
                    return true;
                }
                if (pattern.startsWith(":") && pattern.substring(1).equals(suffix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** {@code "pkg:remote"} → {@code "remote"}；没有冒号时返回 null。 */
    private static String processSuffix(String processName) {
        int colon = processName.indexOf(':');
        if (colon < 0 || colon == processName.length() - 1) {
            return null;
        }
        return processName.substring(colon + 1);
    }

    @Override
    public String toString() {
        if (all) {
            return "all";
        }
        return "packages=" + packages + ", processes=" + processes;
    }
}
