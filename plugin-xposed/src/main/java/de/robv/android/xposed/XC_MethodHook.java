package de.robv.android.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

import de.robv.android.xposed.callbacks.XCallback;

/**
 * 一次方法 hook 的回调与参数容器，与 Xposed API 82 的
 * {@code de.robv.android.xposed.XC_MethodHook} 保持二进制兼容：
 *
 * <ul>
 *   <li>继承 {@link XCallback}（api82 如此），所以 {@code super(priority)} 构造链一致；</li>
 *   <li>优先级常量定义在 {@link XCallback} 上（api82 把它们放在 {@code XCallback}），
 *       这里额外保留一份同名字段，方便按老写法 {@code XC_MethodHook.PRIORITY_HIGHEST} 引用的模块；</li>
 *   <li>{@link Unhook} 实现 {@code IXUnhook<XC_MethodHook>}，{@code getCallback()} 返回回调本身。</li>
 * </ul>
 *
 * <p>行为上与真实 Xposed 的差异（本框架约定）：</p>
 * <ul>
 *   <li>before 回调抛异常时只记日志，<b>原方法照常执行</b>（与 rovo89 的
 *       {@code handleHookedMethod} 一致：{@code param.setResult(null); param.returnEarly = false;}），
 *       异常不会传给访客应用；</li>
 *   <li>after 回调抛异常同样只记日志，不影响返回值 / 异常。</li>
 * </ul>
 * <p>注意：<b>不能</b>把「before 抛异常」当成 {@code setResult(默认值)} 短路。真机踩过：模块里一次
 * 无害的 {@code NoSuchMethodError} 会把 {@code attachBaseContext} 整个跳过，Application 没挂上
 * base context，最后在 {@code onCreate} 里 NPE 崩成 {@code Unable to makeApplication}。</p>
 */
public class XC_MethodHook extends XCallback {

    /** api82 把这些常量放在 XCallback 上；这里镜像一份，兼容两种写法。 */
    public static final int PRIORITY_HIGHEST = XCallback.PRIORITY_HIGHEST;
    public static final int PRIORITY_HIGH = XCallback.PRIORITY_HIGH;
    public static final int PRIORITY_DEFAULT = XCallback.PRIORITY_DEFAULT;
    public static final int PRIORITY_LOW = XCallback.PRIORITY_LOW;
    public static final int PRIORITY_LOWEST = XCallback.PRIORITY_LOWEST;

    public XC_MethodHook() {
        super();
    }

    public XC_MethodHook(int priority) {
        super(priority);
    }

    /** 与 api82 一致：{@code public final int priority} 来自 {@link XCallback}。 */
    public int getPriority() {
        return priority;
    }

    /**
     * 原方法执行<b>之前</b>调用。可以改 {@link MethodHookParam#args}、
     * 用 {@code setResult} 短路、或用 {@code setThrowable} 让调用方收到异常。
     */
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    /** 原方法执行<b>之后</b>调用（before 里 setResult 的情况也会调用）。 */
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    /**
     * 引擎的调用入口。真实的 before/after 是 {@code protected}，框架在同包之外访问不到，
     * 因此暴露两个 {@code final} 转发方法。模块不要覆写它们。
     */
    public final void dispatchBefore(MethodHookParam param) throws Throwable {
        beforeHookedMethod(param);
    }

    /** 见 {@link #dispatchBefore(MethodHookParam)}。 */
    public final void dispatchAfter(MethodHookParam param) throws Throwable {
        afterHookedMethod(param);
    }

    /**
     * 一次 hook 的上下文，与 api82 的 {@code XC_MethodHook.MethodHookParam} 同构。
     *
     * <p>api82 里它继承 {@code XCallback.Param}（非泛型），模块会调
     * {@code getExtra()} / {@code getObjectExtra()} / {@code setObjectExtra()}，
     * 所以这里同样继承，且完整实现那三个方法（见 {@link XCallback.Param}）。</p>
     *
     * <p>字段是 public 的，与 api82 一致（模块会直接读 {@code param.method} /
     * {@code param.thisObject} / {@code param.args}）。</p>
     */
    public static final class MethodHookParam extends XCallback.Param {
        /** 被 hook 的成员：{@code Method} 或 {@code Constructor}。 */
        public Member method;
        /** {@code this}；静态方法与构造方法为 null。 */
        public Object thisObject;
        /** 参数数组，可直接改写。 */
        public Object[] args;

        private Object result;
        private Throwable throwable;
        private boolean returnEarly;

        public MethodHookParam() {
            this.args = new Object[0];
        }

        public MethodHookParam(Member method, Object thisObject, Object[] args) {
            this.method = method;
            this.thisObject = thisObject;
            this.args = args == null ? new Object[0] : args;
        }

        public Object getResult() {
            return result;
        }

        /** 设置返回值，原方法不再执行（before 阶段）。 */
        public void setResult(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = true;
        }

        /** 让调用方直接收到这个异常，原方法不再执行。 */
        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
            this.result = null;
            this.returnEarly = true;
        }

        /** 是否有返回值 / 异常，即是否短路了原方法。 */
        public boolean hasResult() {
            return returnEarly;
        }

        /** api82 有；返回 after 阶段可能改写过的结果（等价于 {@link #getResult()}）。 */
        public Object getResultOrThrowable() throws Throwable {
            if (throwable != null) {
                throw throwable;
            }
            return result;
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        /** 当前挂起的异常（before 里 setThrowable 或原方法抛出的）。 */
        public Throwable getThrowable() {
            return throwable;
        }

        /**
         * 清掉短路标记，让原方法照常执行。
         *
         * <p>框架扩展（非 api82）：{@link #beforeHookedMethod} 抛异常时引擎用它复位参数，
         * 与 rovo89 的 {@code param.setResult(null); param.returnEarly = false;} 等价。</p>
         */
        public void clearResult() {
            this.result = null;
            this.throwable = null;
            this.returnEarly = false;
        }
    }

    /**
     * {@code XposedBridge.hookMethod} 的返回值，与 api82 的
     * {@code XC_MethodHook.Unhook extends IXUnhook<XC_MethodHook>} 一致。
     *
     * <p>一次目标方法只有一条 LSPlant hook，多个模块挂同一方法时由引擎合并成一条链，
     * 所以这里的 {@code unhook()} 只摘掉「自己那个回调」。</p>
     */
    public static final class Unhook implements de.robv.android.xposed.callbacks.IXUnhook<XC_MethodHook> {
        private final XC_MethodHook callback;
        private final Member hookedMethod;
        private final Runnable unhookAction;

        public Unhook(XC_MethodHook callback, Member hookedMethod, Runnable unhookAction) {
            this.callback = callback;
            this.hookedMethod = hookedMethod;
            this.unhookAction = unhookAction;
        }

        /** api82 有；返回被注册的回调。 */
        @Override
        public XC_MethodHook getCallback() {
            return callback;
        }

        /**
         * 便捷方法（非 api82 成员）：被 hook 的目标。
         * api82 里目标只能从回调的 {@code param.method} 拿。
         */
        public Member getHookedMethod() {
            return hookedMethod;
        }

        @Override
        public void unhook() {
            if (unhookAction != null) {
                unhookAction.run();
            }
        }

        @Override
        public String toString() {
            return "XC_MethodHook.Unhook{" + hookedMethod + '}';
        }
    }
}
