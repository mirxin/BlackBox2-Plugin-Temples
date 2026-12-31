package de.robv.android.xposed.callbacks;

import android.content.res.XResources;

/**
 * {@code IXposedHookInitPackageResources} 的入口参数。
 *
 * <p>继承 {@link XCallback.Param} 是 api82 的既有结构（模块可能对任何 Param 调
 * {@code getExtra()} / {@code getObjectExtra()}），这里保持同构。</p>
 */
public class XC_InitPackageResources {

    public static final class InitPackageResourcesParam extends XCallback.Param {
        /** 被替换资源的包名（访客包名）。 */
        public String packageName;

        /**
         * 该包的资源对象。
         *
         * <p><b>本框架是 null</b>：要提供非 null 的 {@code XResources} 就必须把访客的
         * {@code Resources} 换成本类的实例，而 {@code XResources} 只能从
         * {@code AssetManager} 重建（拿不到访客已加载的 {@code ResourcesImpl} 内部状态），
         * 换掉会让访客自己的资源读取全面失效。模块若写了
         * {@code resparam.res.setReplacement(...)} 会拿到 {@code NullPointerException} ——
         * 加载时会打一条警告，这是已知限制，不是 bug。</p>
         */
        public XResources res;
    }
}
