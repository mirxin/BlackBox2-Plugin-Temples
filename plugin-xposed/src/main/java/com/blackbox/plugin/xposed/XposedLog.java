package com.blackbox.plugin.xposed;

import android.util.Log;

/**
 * Xposed 侧的日志统一入口。
 *
 * <p>排查时一条命令就够：</p>
 * <pre>
 *   adb logcat -s BlackBoxXposed
 *   adb logcat -s BlackBoxXposed:XposedManager:XposedHookEngine
 * </pre>
 *
 * <p>日志按<b>阶段</b>打了固定前缀，方便直接 grep 出「模块卡在哪一步」：</p>
 * <table>
 *   <tr><td>{@code [config]}</td><td>读 config.json</td></tr>
 *   <tr><td>{@code [scope]}</td><td>作用域匹配</td></tr>
 *   <tr><td>{@code [inspect]}</td><td>APK 检查（入口 / native / dex / api 版本）</td></tr>
 *   <tr><td>{@code [loader]}</td><td>DexClassLoader 与入口实例化</td></tr>
 *   <tr><td>{@code [hook]}</td><td>方法 hook 安装</td></tr>
 *   <tr><td>{@code [call]}</td><td>回调执行</td></tr>
 * </table>
 */
public final class XposedLog {
    public static final String TAG = "BlackBoxXposed";

    /** 阶段前缀。写成常量避免各处手写不一致，grep 才可靠。 */
    public static final String CONFIG = "[config] ";
    public static final String SCOPE = "[scope] ";
    public static final String INSPECT = "[inspect] ";
    public static final String LOADER = "[loader] ";
    public static final String HOOK = "[hook] ";
    public static final String CALL = "[call] ";

    private XposedLog() {
    }

    public static void v(String message) {
        // verbose 默认不输出到 logcat，只有 -v 才可见；排查时用 d 更稳
        Log.d(TAG, message);
    }

    public static void d(String message) {
        Log.d(TAG, message);
    }

    public static void i(String message) {
        Log.i(TAG, message);
    }

    public static void w(String message) {
        Log.w(TAG, message);
    }

    public static void e(String message) {
        Log.e(TAG, message);
    }

    public static void e(String message, Throwable t) {
        if (t == null) {
            Log.e(TAG, message);
        } else {
            Log.e(TAG, message, t);
        }
    }

    /** 模块自己的日志：{@code [id] message}。 */
    public static void module(String moduleId, String message) {
        Log.i(TAG, "[" + moduleId + "] " + message);
    }

    public static void moduleError(String moduleId, String message, Throwable t) {
        Log.e(TAG, "[" + moduleId + "] " + message, t);
    }

    /**
     * 带阶段的模块日志：{@code [id][stage] message}。
     *
     * @param stage 用本类的 {@code CONFIG/LOADER/HOOK/...} 常量
     */
    public static void stage(String moduleId, String stage, String message) {
        Log.i(TAG, "[" + moduleId + "]" + stage + message);
    }

    /**
     * @param t 可为 null（此时不打印堆栈，避免 logcat 里出现无意义的 "null" 栈）
     */
    public static void stageError(String moduleId, String stage, String message, Throwable t) {
        if (t == null) {
            Log.e(TAG, "[" + moduleId + "]" + stage + message);
        } else {
            Log.e(TAG, "[" + moduleId + "]" + stage + message, t);
        }
    }

    /**
     * 把异常压成「异常类名: 消息」一行，用于拼日志。
     *
     * <p>排查模块加载失败时最需要的是<b>最内层</b>的原因：
     * {@code DexClassLoader} 常把真实原因包在
     * {@code NoClassDefFoundError → ClassNotFoundException} 里，只打最外层等于没打。</p>
     */
    public static String describe(Throwable t) {
        if (t == null) {
            return "null";
        }
        StringBuilder builder = new StringBuilder();
        Throwable current = t;
        int depth = 0;
        while (current != null && depth < 5) {
            if (depth > 0) {
                builder.append(" <- ");
            }
            builder.append(current.getClass().getSimpleName());
            String message = current.getMessage();
            if (message != null && !message.isEmpty()) {
                builder.append(": ").append(message);
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
            depth++;
        }
        return builder.toString();
    }
}
