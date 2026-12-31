package de.robv.android.xposed.callbacks;

import android.os.Bundle;

import java.io.Serializable;

/**
 * 所有回调的公共基类，对应 Xposed API 82 的 {@code de.robv.android.xposed.callbacks.XCallback}。
 *
 * <p>存在的意义是<b>二进制兼容</b>：api82 的 {@code XC_MethodHook} / {@code XC_LoadPackage.LoadPackageParam}
 * 等类型都继承它，模块代码里会出现</p>
 * <pre>
 *   new XC_MethodHook(XCallback.PRIORITY_HIGHEST) { ... }
 *   param.setObjectExtra("key", value)
 * </pre>
 * <p>这类引用在链接期要求 {@code XCallback} 与 {@code XCallback$Param} 真实存在且签名一致，否则模块
 * 一加载就 {@code NoSuchClassDefFoundError} / {@code NoSuchMethodError}。这里按 api82 的签名复刻。</p>
 */
public abstract class XCallback {

    /** 数值越大越先执行。与 api82 的常量值一致。 */
    public static final int PRIORITY_DEFAULT = 50;
    public static final int PRIORITY_LOWEST = -10000;
    public static final int PRIORITY_LOW = -1000;
    public static final int PRIORITY_HIGH = 1000;
    public static final int PRIORITY_HIGHEST = 10000;

    /** 回调优先级。api82 里是 public final 字段，模块可能直接读它。 */
    public final int priority;

    public XCallback() {
        this.priority = PRIORITY_DEFAULT;
    }

    public XCallback(int priority) {
        this.priority = priority;
    }

    /**
     * 回调参数的基类。api82 里通过它携带一个可跨回调传递的 {@code Bundle extra}，
     * 并且额外提供「往 extra 里塞任意对象」的便捷方法。
     *
     * <p><b>签名必须与 api82 完全一致</b>：{@code getExtra()Landroid/os/Bundle;}、
     * {@code getObjectExtra(Ljava/lang/String;)Ljava/lang/Object;}、
     * {@code setObjectExtra(Ljava/lang/String;Ljava/lang/Object;)V}。真机踩过：QAuxiliary 的
     * xp51 兼容层在 before/after 里就调这两个方法，只缺其中任何一个都会在链接期
     * {@code NoSuchMethodError}，进而把整个 {@code attachBaseContext} 打断（见 AGENTS_MEMORY §3.7）。</p>
     */
    public static abstract class Param {

        private Bundle extra;

        /** api82 语义：首次访问时创建，之后的回调共享同一个 Bundle。 */
        public synchronized Bundle getExtra() {
            if (extra == null) {
                extra = new Bundle();
            }
            return extra;
        }

        /** 从 extra 里取回 {@link #setObjectExtra} 存进去的对象；不存在或不认识则返回 null。 */
        @SuppressWarnings("deprecation") // Bundle.getSerializable 在 API 33 起标 deprecated，但它是唯一诚实的语义
        public Object getObjectExtra(String key) {
            Serializable o = getExtra().getSerializable(key);
            if (o instanceof SerializeWrapper) {
                return ((SerializeWrapper) o).object;
            }
            return null;
        }

        /** 往 extra 里塞任意对象（用 {@link Serializable} 包装，与 api82 一致）。 */
        @SuppressWarnings("deprecation")
        public void setObjectExtra(String key, Object o) {
            getExtra().putSerializable(key, new SerializeWrapper(o));
        }

        /**
         * api82 内部用来把任意对象塞进 {@code Bundle} 的包装类。
         * 名字与 {@code serialVersionUID} 保持与官方一致，便于跨进程序列化时互通。
         */
        private static class SerializeWrapper implements Serializable {

            private static final long serialVersionUID = 1L;

            private final Object object;

            SerializeWrapper(Object o) {
                object = o;
            }
        }
    }
}
