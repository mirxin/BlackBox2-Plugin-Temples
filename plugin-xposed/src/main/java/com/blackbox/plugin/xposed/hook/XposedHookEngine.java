package com.blackbox.plugin.xposed.hook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import xin.micro.blackbox.lsplant.HookCallback;
import xin.micro.blackbox.lsplant.HookHandle;
import xin.micro.blackbox.lsplant.LSPlantHook;
import com.blackbox.plugin.xposed.XposedLog;

/**
 * Xposed 方法 hook 的唯一实现点。
 *
 * <p><b>这是全项目唯一允许直接使用 LSPlant 的地方</b>（DEVELOPER.md 规定
 * 「lsplant 只给插件用」，Xposed 支持是经确认的例外）。其它类一律通过
 * {@code de.robv.android.xposed.XposedBridge} 间接使用，这样以后更换 ART hook
 * 后端只需要改这一个文件。</p>
 *
 * <h3>一条目标 = 一条 LSPlant hook</h3>
 * <p>LSPlant 对同一个 {@link Member} 只能 hook 一次。多个模块（或同一模块多次）
 * hook 同一个方法时，这里把它们串成一条链：第一次 hook 时安装 LSPlant，
 * 之后只往链上加回调；链空了才真正 unhook。这与 Xposed 的语义一致，
 * 也避免了「第二个模块 hook 失败」。</p>
 *
 * <h3>执行顺序</h3>
 * <p>before 回调按 priority <b>降序</b>执行（{@link XC_MethodHook#PRIORITY_HIGHEST} 先跑），
 * 与 Xposed 一致；after 回调按<b>相反</b>顺序执行（后进先出），同样与 rovo89 的
 * {@code handleHookedMethod} 一致 —— 高优先级回调的 after 最后收尾，能观察到低优先级
 * 回调的改动。任意 before 回调 {@code setResult}/{@code setThrowable} 之后，<b>剩余 before
 * 回调不再执行</b>（after 仍然对该回调之前已执行的那些执行）。</p>
 *
 * <h3>异常</h3>
 * <p>模块回调抛出的任何异常都被吞掉并记日志：访客应用不能因为模块写错而崩溃。
 * <b>before 回调出错时原方法照常执行</b>（只清掉它可能留下的短路标记），不是「返回默认值」。
 * 真机踩过：QAuxiliary 的 xp51 兼容层缺 API 抛 {@code NoSuchMethodError}，旧策略把
 * {@code attachBaseContext} 整段跳过，Application 没挂上 base context，最后在
 * {@code QFixApplication.onCreate} 里 NPE 崩成 {@code Unable to makeApplication}。</p>
 */
public final class XposedHookEngine {

    private static final String TAG = "XposedHookEngine";

    /**
     * {@link Member} 为键。{@code Method.equals} 对「同一声明、来自不同 Class 实例」
     * 也是 true，而 LSPlant 需要的是真实的 ArtMethod；因此键里同时用 objects 判等
     * 会出问题，这里明确用 {@link Member} 的 equals/hashCode —— 同一个方法从同一
     * ClassLoader 上取到的 {@code Method} 反射对象是相等的。
     */
    private static final Map<Member, HookedMethod> HOOKED = new HashMap<>();

    private XposedHookEngine() {
    }

    /**
     * 给目标方法挂一个回调。
     *
     * @throws IllegalStateException 目标已被框架外的代码 hook（LSPlant 拒绝），或 LSPlant 初始化失败
     */
    public static synchronized XC_MethodHook.Unhook hookMethod(final Member member,
                                                              final XC_MethodHook callback) {
        if (member == null) {
            throw new IllegalArgumentException("member == null");
        }
        if (callback == null) {
            throw new IllegalArgumentException("callback == null");
        }
        if (!(member instanceof Method) && !(member instanceof Constructor)) {
            throw new IllegalArgumentException("only Method / Constructor can be hooked: " + member);
        }

        HookedMethod hooked = HOOKED.get(member);
        if (hooked == null) {
            hooked = new HookedMethod(member);
            installLsPlantHook(member, hooked);
            HOOKED.put(member, hooked);
        }
        final HookRecord record = new HookRecord(callback);
        hooked.add(record);

        return new XC_MethodHook.Unhook(callback, member, new Runnable() {
            @Override
            public void run() {
                unhook(member, record);
            }
        });
    }

    /** 目标是否被本框架 hook 过。 */
    public static synchronized boolean isHooked(Member member) {
        return member != null && HOOKED.containsKey(member);
    }

    /** 当前一共挂着多少个目标（调试用）。 */
    public static synchronized int hookedMethodCount() {
        return HOOKED.size();
    }

    private static synchronized void unhook(Member member, HookRecord record) {
        HookedMethod hooked = HOOKED.get(member);
        if (hooked == null) {
            return;
        }
        hooked.remove(record);
        if (hooked.isEmpty()) {
            HOOKED.remove(member);
            try {
                if (member instanceof Constructor) {
                    LSPlantHook.unhookConstructor((Constructor<?>) member);
                } else {
                    LSPlantHook.unhookMethod((Method) member);
                }
                XposedLog.d("unhooked " + member);
            } catch (Throwable t) {
                XposedLog.e("unhook failed for " + member, t);
            }
        }
    }

    private static void installLsPlantHook(final Member member, final HookedMethod hooked) {
        HookCallback lsplantCallback = new HookCallback() {
            @Override
            public Object onHooked(HookHandle handle, Object receiver, Object[] args) throws Throwable {
                return dispatch(handle, hooked, receiver, args == null ? new Object[0] : args);
            }
        };

        HookHandle handle;
        try {
            if (member instanceof Constructor) {
                handle = LSPlantHook.hookConstructor((Constructor<?>) member, lsplantCallback);
            } else {
                handle = LSPlantHook.hookMethod((Method) member, lsplantCallback);
            }
        } catch (Throwable t) {
            throw new IllegalStateException("LSPlant refused to hook " + member, t);
        }
        if (handle == null) {
            throw new IllegalStateException("LSPlant refused to hook " + member);
        }
        XposedLog.d("hooked " + member);
    }

    /**
     * 链式分发：before → 原方法 → after。
     *
     * @param receiver 非静态方法的 this / 构造方法里正在构造的对象；静态方法为 null
     * @param args     真实参数（不含 this）
     */
    private static Object dispatch(HookHandle handle, HookedMethod hooked,
                                   Object receiver, Object[] args) throws Throwable {
        Member member = hooked.member;
        List<HookRecord> snapshot = hooked.snapshot();

        XC_MethodHook.MethodHookParam param =
                new XC_MethodHook.MethodHookParam(member, receiver, args);

        // 已执行 before 的回调（after 只对这些执行，且按相反顺序）
        List<HookRecord> executed = new ArrayList<>(snapshot.size());
        boolean earlyReturn = false;

        for (HookRecord record : snapshot) {
            XC_MethodHook callback = record.callback;
            try {
                callback.dispatchBefore(param);
            } catch (Throwable t) {
                XposedLog.e("beforeHookedMethod of " + member + " threw", t);
                // 与 rovo89 的 handleHookedMethod 一致：模块自己炸了不代表原方法该被跳过。
                // 旧实现这里 setResult(默认值) 短路原方法，等于把模块的一次无害异常放大成
                // 访客崩溃（attachBaseContext 被跳过 → Application 无 base context → onCreate NPE）。
                param.clearResult();
            }
            executed.add(record);
            if (param.hasResult() || param.hasThrowable()) {
                earlyReturn = true;
                break;
            }
        }

        if (!earlyReturn) {
            try {
                Object result = invokeOriginal(handle, member, receiver, args);
                param.setResult(result);
            } catch (Throwable t) {
                param.setThrowable(unwrapInvocationTarget(t));
            }
        }

        // after 按 before 的逆序执行（后进先出），与 rovo89 的 `while (--afterIdx >= 0)` 一致：
        // 高优先级回调的 after 最后收尾，能看到低优先级回调对结果的改动。
        for (int i = executed.size() - 1; i >= 0; i--) {
            // 与 rovo89 一致：after 抛异常时回滚它已经改过的结果/异常，
            // 不让「半途炸掉」的回调留下一个不完整的 param。
            Object lastResult = param.getResult();
            Throwable lastThrowable = param.getThrowable();
            try {
                executed.get(i).callback.dispatchAfter(param);
            } catch (Throwable t) {
                XposedLog.e("afterHookedMethod of " + member + " threw", t);
                if (lastThrowable == null) {
                    param.setResult(lastResult);
                } else {
                    param.setThrowable(lastThrowable);
                }
            }
        }

        Throwable throwable = param.getThrowable();
        if (throwable != null) {
            throw throwable;
        }
        return param.getResult();
    }

    private static Object invokeOriginal(HookHandle handle, Member member,
                                         Object receiver, Object[] args) throws Throwable {
        // 构造方法：Handle 的语义是「执行原 <init> 方法体」，receiver 必须传正在构造的对象。
        return handle.invokeOriginal(receiver, args);
    }

    /** 反射调用把目标异常包在 InvocationTargetException 里，剥掉再交给调用方。 */
    private static Throwable unwrapInvocationTarget(Throwable t) {
        if (t instanceof java.lang.reflect.InvocationTargetException) {
            Throwable cause = ((java.lang.reflect.InvocationTargetException) t).getTargetException();
            if (cause != null) {
                return cause;
            }
        }
        return t;
    }

    /** 一个目标方法上挂着的所有回调。 */
    private static final class HookedMethod {
        private final Member member;
        private final List<HookRecord> records = new ArrayList<>();
        private volatile List<HookRecord> snapshot = Collections.emptyList();
        private long sequence;

        HookedMethod(Member member) {
            this.member = member;
        }

        synchronized void add(HookRecord record) {
            record.sequence = sequence++;
            records.add(record);
            republish();
        }

        synchronized void remove(HookRecord record) {
            records.remove(record);
            republish();
        }

        synchronized boolean isEmpty() {
            return records.isEmpty();
        }

        /**
         * 发布一份不可变快照：调用链上只读它，避免 hook 期间持有锁
         * （回调里再去 hook / unhook 会死锁）。
         */
        private void republish() {
            List<HookRecord> copy = new ArrayList<>(records);
            Collections.sort(copy, new Comparator<HookRecord>() {
                @Override
                public int compare(HookRecord a, HookRecord b) {
                    if (a.callback.getPriority() != b.callback.getPriority()) {
                        // 数值越小越先执行：PRIORITY_HIGHEST(10000) 是最先还是最后？
                        // 真实 Xposed 里 PRIORITY_HIGHEST = 10000 且「数值大的先执行」，
                        // 这里保持一致：降序。
                        return a.callback.getPriority() > b.callback.getPriority() ? -1 : 1;
                    }
                    // priority 相同按注册顺序，保证行为可复现
                    return a.sequence < b.sequence ? -1 : (a.sequence == b.sequence ? 0 : 1);
                }
            });
            snapshot = Collections.unmodifiableList(copy);
        }

        List<HookRecord> snapshot() {
            return snapshot;
        }
    }

    /** 一条注册记录：回调 + 所属模块（用于日志）。 */
    private static final class HookRecord {
        private final XC_MethodHook callback;
        private long sequence;

        HookRecord(XC_MethodHook callback) {
            this.callback = callback;
        }
    }
}
