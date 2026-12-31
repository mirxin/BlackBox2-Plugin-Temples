package android.content.res;

/**
 * 把资源请求转发到<b>另一个</b> {@link Resources} 实例（通常是模块自己的
 * {@link XModuleResources}）上的某个 id。
 *
 * <p>模块一般不会直接 new 它，而是用 {@link XModuleResources#fwd(int)}：</p>
 * <pre>
 *   XModuleResources modRes = XModuleResources.createInstance(modulePath, null);
 *   resparam.res.setReplacement(R.string.app_name, modRes.fwd(R.string.module_name));
 * </pre>
 *
 * <p>与官方 api82 逐字段一致（两个 final 字段 + 两个 getter），模块编译期按这些签名
 * 绑定，少一个就是 {@code NoSuchMethodError}。</p>
 */
public class XResForwarder {

    private final Resources res;
    private final int id;

    public XResForwarder(Resources res, int id) {
        this.res = res;
        this.id = id;
    }

    /** 转发目标的 Resources。 */
    public Resources getResources() {
        return res;
    }

    /** 转发目标的资源 id。 */
    public int getId() {
        return id;
    }
}
