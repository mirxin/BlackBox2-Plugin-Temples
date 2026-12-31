package de.robv.android.xposed.callbacks;

/**
 * 取消一次 hook 的句柄接口，与 Xposed API 82 的
 * {@code de.robv.android.xposed.callbacks.IXUnhook<T>} 完全一致。
 *
 * <p>api82 里它是<b>带类型参数的接口</b>，{@code XC_MethodHook.Unhook implements
 * IXUnhook<XC_MethodHook>}。模块如果写 {@code IXUnhook<?> u = ...} 或调
 * {@link #getCallback()}，签名必须对得上，否则链接期就失败。</p>
 *
 * @param <T> 回调类型，例如 {@code XC_MethodHook}
 */
public interface IXUnhook<T> {

    /** 被注册的那个回调对象。 */
    T getCallback();

    /** 取消 hook（幂等，重复调用无副作用）。 */
    void unhook();
}
