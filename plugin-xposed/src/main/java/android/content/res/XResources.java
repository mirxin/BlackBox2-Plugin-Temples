package android.content.res;

import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;
import android.util.SparseArray;
import android.util.TypedValue;

import java.util.HashMap;
import java.util.Map;

/**
 * 带「资源替换」能力的 {@link Resources} 子类。
 *
 * <h3>本框架支持到什么程度（务必先读）</h3>
 * <p>官方 Xposed 在 zygote 里把<b>系统</b>的 {@code Resources} 换成 {@code XResources}，
 * 所以任何应用读任何资源都会先经过替换表。本框架<b>没有 zygote 注入点</b>（见
 * {@code IXposedHookInitPackageResources} 的说明），做不到这一步。因此：</p>
 * <ul>
 *   <li><b>能用的</b>：{@link XModuleResources}（模块自己的资源视图）继承本类，
 *       所以模块对自己 APK 里的资源可以 {@code setReplacement} / {@code getReplacement}，
 *       这是模块在 {@code initZygote} 里自用的常见场景；</li>
 *   <li><b>不能用的</b>：{@code resparam.res.setReplacement(...)} 这种「替换访客应用
 *       资源」的写法 —— {@code resparam.res} 是访客真实的 {@code Resources}，不是本类，
 *       调用会 {@code NoSuchMethodError}。资源 hook 入口本身也不会被调用。</li>
 * </ul>
 *
 * <h3>为什么必须存在这个类</h3>
 * <p>模块按 api82 编译，{@code XModuleResources} 的 {@code createInstance(String, XResources)}
 * 第二个参数就是本类。没有它，{@code XModuleResources} 也链接不上 —— 而模块一旦在
 * {@code handleLoadPackage} 里碰到 {@code NoClassDefFoundError}，<b>整个入口直接失败，
 * 一个 hook 都挂不上</b>（真机踩到的 VHax 就是这样）。</p>
 *
 * <p>替换表按「资源 id → 替换值」存，<b>不区分 Resources 实例</b>：本框架里能走到
 * 替换表的只有模块自己的资源视图，实例维度没有意义。官方按 {@code resDir} 再分一层，
 * 那是为了支持「同一 id 在不同应用里有不同替换」，本框架用不到。</p>
 */
public class XResources extends Resources {

    /** 资源 id → 替换值（{@link XResForwarder} / String / Integer / Boolean …）。 */
    private static final SparseArray<Object> sReplacements = new SparseArray<>();

    /** 本实例对应的 APK 路径；仅用于日志与 {@link #getPackageName()}。 */
    private final String resDir;

    /** 包级私有：只由 {@link XModuleResources} 构造。 */
    XResources(AssetManager assets, DisplayMetrics metrics, Configuration config, String resDir) {
        super(assets, metrics, config);
        this.resDir = resDir;
    }

    /**
     * 本资源视图所属的包名。
     *
     * <p>从 APK 的 {@code AndroidManifest.xml} 解析代价太高，这里退化成「路径里的
     * 文件名」，够模块做日志与去重用。要真实包名请用
     * {@code PackageManager.getPackageArchiveInfo(...)}。</p>
     */
    public String getPackageName() {
        if (resDir == null) {
            return "android";
        }
        int slash = resDir.lastIndexOf('/');
        String name = slash >= 0 ? resDir.substring(slash + 1) : resDir;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // ---------------------------------------------------------------------
    // 设置替换
    // ---------------------------------------------------------------------

    /** 替换本资源视图里的 {@code id}。{@code replacement} 为 null 表示移除。 */
    public void setReplacement(int id, Object replacement) {
        if (id == 0) {
            throw new IllegalArgumentException("id 0 is not an allowed resource identifier");
        }
        synchronized (sReplacements) {
            if (replacement == null) {
                sReplacements.remove(id);
            } else {
                sReplacements.put(id, replacement);
            }
        }
    }

    /** 按全名替换，例如 {@code com.example:string/app_name}。 */
    public void setReplacement(String fullName, Object replacement) {
        int id = getIdentifier(fullName, null, null);
        if (id == 0) {
            throw new NotFoundException(fullName);
        }
        setReplacement(id, replacement);
    }

    /** 按 pkg / type / name 三段替换。 */
    public void setReplacement(String pkg, String type, String name, Object replacement) {
        int id = getIdentifier(name, type, pkg);
        if (id == 0) {
            throw new NotFoundException(pkg + ":" + type + "/" + name);
        }
        setReplacement(id, replacement);
    }

    /**
     * 系统级替换（{@code android} 包里的资源）。
     *
     * <p><b>本框架是空实现</b>：它要求把系统 {@code Resources} 换成 {@code XResources}，
     * 那需要 zygote 注入点。保留方法只为编译兼容 —— 模块在 {@code initZygote} 里调用它
     * 不会崩，但也不会生效，首次调用会打一条日志。</p>
     */
    public static void setSystemWideReplacement(int id, Object replacement) {
        logUnsupportedOnce("setSystemWideReplacement(int, Object)");
    }

    /** 见 {@link #setSystemWideReplacement(int, Object)}。 */
    public static void setSystemWideReplacement(String fullName, Object replacement) {
        logUnsupportedOnce("setSystemWideReplacement(String, Object)");
    }

    /** 见 {@link #setSystemWideReplacement(int, Object)}。 */
    public static void setSystemWideReplacement(String pkg, String type, String name,
                                                Object replacement) {
        logUnsupportedOnce("setSystemWideReplacement(String, String, String, Object)");
    }

    private static volatile boolean sUnsupportedLogged;

    private static void logUnsupportedOnce(String what) {
        if (sUnsupportedLogged) {
            return;
        }
        sUnsupportedLogged = true;
        de.robv.android.xposed.XposedBridge.log("XResources." + what
                + " is a no-op in this framework (no zygote injection point)");
    }

    // ---------------------------------------------------------------------
    // 读取替换
    // ---------------------------------------------------------------------

    /** 取 {@code id} 的替换值；没有替换返回 null。 */
    protected Object getReplacement(int id) {
        if (id <= 0) {
            return null;
        }
        synchronized (sReplacements) {
            return sReplacements.get(id);
        }
    }

    // ---------------------------------------------------------------------
    // 覆盖取资源的方法，让替换生效
    // ---------------------------------------------------------------------
    //
    // 只覆盖模块真正会用到的几种（字符串 / 布尔 / 颜色 / 尺寸 / Drawable / 数组）。
    // 每种都遵循同一个模式：先看替换表，命中就按替换值返回，否则 super。

    @Override
    public boolean getBoolean(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof Boolean) {
            return (Boolean) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getBoolean(forwarder.getId());
        }
        return super.getBoolean(id);
    }

    @Override
    public int getInteger(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof Integer) {
            return (Integer) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getInteger(forwarder.getId());
        }
        return super.getInteger(id);
    }

    @Override
    public int getColor(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof Integer) {
            return (Integer) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getColor(forwarder.getId());
        }
        return super.getColor(id);
    }

    @Override
    public ColorStateList getColorStateList(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof ColorStateList) {
            return (ColorStateList) replacement;
        }
        if (replacement instanceof Integer) {
            return ColorStateList.valueOf((Integer) replacement);
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getColorStateList(forwarder.getId());
        }
        return super.getColorStateList(id);
    }

    @Override
    public float getDimension(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof DimensionReplacement) {
            return ((DimensionReplacement) replacement).getDimension(getDisplayMetrics());
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getDimension(forwarder.getId());
        }
        return super.getDimension(id);
    }

    @Override
    public int getDimensionPixelOffset(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof DimensionReplacement) {
            return ((DimensionReplacement) replacement).getDimensionPixelOffset(getDisplayMetrics());
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getDimensionPixelOffset(forwarder.getId());
        }
        return super.getDimensionPixelOffset(id);
    }

    @Override
    public int getDimensionPixelSize(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof DimensionReplacement) {
            return ((DimensionReplacement) replacement).getDimensionPixelSize(getDisplayMetrics());
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getDimensionPixelSize(forwarder.getId());
        }
        return super.getDimensionPixelSize(id);
    }

    @Override
    public Drawable getDrawable(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof DrawableLoader) {
            try {
                Drawable drawable = ((DrawableLoader) replacement).newDrawable(this, id);
                if (drawable != null) {
                    return drawable;
                }
            } catch (Throwable t) {
                de.robv.android.xposed.XposedBridge.log(t);
            }
        } else if (replacement instanceof Integer) {
            return new ColorDrawable((Integer) replacement);
        } else if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getDrawable(forwarder.getId());
        }
        return super.getDrawable(id);
    }

    @Override
    public CharSequence getText(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof CharSequence) {
            return (CharSequence) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getText(forwarder.getId());
        }
        return super.getText(id);
    }

    @Override
    public String getString(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof CharSequence) {
            return replacement.toString();
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getString(forwarder.getId());
        }
        return super.getString(id);
    }

    @Override
    public CharSequence[] getTextArray(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof CharSequence[]) {
            return (CharSequence[]) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getTextArray(forwarder.getId());
        }
        return super.getTextArray(id);
    }

    @Override
    public String[] getStringArray(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof String[]) {
            return (String[]) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getStringArray(forwarder.getId());
        }
        return super.getStringArray(id);
    }

    @Override
    public int[] getIntArray(int id) throws NotFoundException {
        Object replacement = getReplacement(id);
        if (replacement instanceof int[]) {
            return (int[]) replacement;
        }
        if (replacement instanceof XResForwarder) {
            XResForwarder forwarder = (XResForwarder) replacement;
            return forwarder.getResources().getIntArray(forwarder.getId());
        }
        return super.getIntArray(id);
    }

    // ---------------------------------------------------------------------
    // 工具
    // ---------------------------------------------------------------------

    /**
     * 生成一个「假资源 id」：{@code 0x7e000000 | (resName.hashCode() & 0xffffff)}。
     *
     * <p>同一个 {@code resName} 多次调用返回同一个 id，模块可以用它把「只存在于模块
     * APK 里的资源」登记进替换表。</p>
     */
    public static int getFakeResId(String resName) {
        return 0x7e000000 | (resName.hashCode() & 0x00ffffff);
    }

    /** 同上，用 {@code res.getResourceName(id)} 做哈希源。 */
    public static int getFakeResId(Resources res, int id) {
        return getFakeResId(res.getResourceName(id));
    }

    /** 把 {@code res} 里的 {@code id} 登记成假 id，返回该假 id。 */
    public int addResource(Resources res, int id) {
        int fakeId = getFakeResId(res, id);
        synchronized (sReplacements) {
            if (sReplacements.indexOfKey(fakeId) < 0) {
                setReplacement(fakeId, new XResForwarder(res, id));
            }
        }
        return fakeId;
    }

    /**
     * Drawable 替换回调。官方从 Xposed 2.1 起要求用这个而不是直接塞 {@code Drawable}：
     * Drawable 有状态、不能复用，必须每次现造。
     */
    public abstract static class DrawableLoader {
        public abstract Drawable newDrawable(XResources res, int id) throws Throwable;

        public Drawable newDrawableForDensity(XResources res, int id, int density) throws Throwable {
            return newDrawable(res, id);
        }
    }

    /** 尺寸替换：{@code value} 按 {@code unit}（{@code TypedValue.COMPLEX_UNIT_*}）解释。 */
    public static class DimensionReplacement {
        private final float value;
        private final int unit;

        public DimensionReplacement(float value, int unit) {
            this.value = value;
            this.unit = unit;
        }

        public float getDimension(DisplayMetrics metrics) {
            return TypedValue.applyDimension(unit, value, metrics);
        }

        public int getDimensionPixelOffset(DisplayMetrics metrics) {
            return (int) TypedValue.applyDimension(unit, value, metrics);
        }

        public int getDimensionPixelSize(DisplayMetrics metrics) {
            float pixels = TypedValue.applyDimension(unit, value, metrics);
            int result = (int) (pixels + 0.5f);
            if (result != 0) {
                return result;
            }
            if (value == 0) {
                return 0;
            }
            return value > 0 ? 1 : -1;
        }
    }
}
