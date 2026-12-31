package de.robv.android.xposed;

/**
 * 用固定返回值替换整个方法体：{@code beforeHookedMethod} 里 {@code setResult(result)}，
 * 原方法不再执行。
 *
 * <p>构造参数为 null 时按返回值类型的默认值返回（0 / false / null / 空字符串），
 * 与 Xposed 一致；注意本框架对 {@code void} 方法同样适用（返回值被丢弃）。</p>
 */
public abstract class XC_MethodReplacement extends XC_MethodHook {

    public XC_MethodReplacement() {
        super();
    }

    public XC_MethodReplacement(int priority) {
        super(priority);
    }

    @Override
    protected final void beforeHookedMethod(MethodHookParam param) throws Throwable {
        try {
            Object result = replaceHookedMethod(param);
            param.setResult(result);
        } catch (Throwable t) {
            // 替换函数自己抛了：交给调用方，原方法仍然不执行
            param.setThrowable(t);
        }
    }

    @Override
    protected final void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    /**
     * 返回「原方法应该返回的值」。参数 {@code param} 可以读 {@code args} /
     * {@code thisObject}，也可以通过 {@code param.setResult()} 提前决定。
     */
    protected abstract Object replaceHookedMethod(MethodHookParam param) throws Throwable;

    /** 直接返回 {@code result} 的替换器。 */
    public static XC_MethodReplacement returnConstant(final Object result) {
        return returnConstant(PRIORITY_DEFAULT, result);
    }

    public static XC_MethodReplacement returnConstant(int priority, final Object result) {
        return new XC_MethodReplacement(priority) {
            @Override
            protected Object replaceHookedMethod(MethodHookParam param) {
                return result;
            }
        };
    }

    /** 返回 {@code true} 的替换器（布尔方法专用）。 */
    public static XC_MethodReplacement returnTrue() {
        return returnConstant(Boolean.TRUE);
    }

    /** 返回 {@code false} 的替换器（布尔方法专用）。 */
    public static XC_MethodReplacement returnFalse() {
        return returnConstant(Boolean.FALSE);
    }
}
