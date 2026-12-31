package com.boxdebug.layout;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.boxdebug.core.HookRegistry;
import com.boxdebug.core.NativeDebug;
import com.boxdebug.core.ProcessPeer;
import com.boxdebug.core.ProcessRegistry;
import com.boxdebug.core.SavedAddress;
import com.boxdebug.core.Storage;
import com.boxdebug.core.StoredMethod;
import com.boxdebug.nativebridge.NativeBridge;

import java.util.List;

/**
 * 设置页：进程信息、空间偏好、native 库状态、持久化数据清理。
 *
 * <p>刻意做得很薄——插件没有太多可配置项，把能自检的信息摆出来比放一堆开关更有用。</p>
 */
public final class SettingsScreen implements Screen {

    private final Context context;
    private final Storage storage;
    private final NativeDebug nativeDebug;
    private final HookRegistry hooks;
    private final ProcessRegistry processes;
    private final ScreenHost host;

    private final ScrollView root;
    private final LinearLayout content;

    public SettingsScreen(Context context, Storage storage, NativeDebug nativeDebug,
                          HookRegistry hooks, ProcessRegistry processes, ScreenHost host) {
        this.context = context;
        this.storage = storage;
        this.nativeDebug = nativeDebug;
        this.hooks = hooks;
        this.processes = processes;
        this.host = host;

        root = new ScrollView(context);
        root.setBackgroundColor(Ui.BG);
        content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(context, 14), Ui.dp(context, 14),
                Ui.dp(context, 14), Ui.dp(context, 14));
        root.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    @Override
    public void onShown() {
        rebuild();
    }

    private void rebuild() {
        content.removeAllViews();

        section("调试进程");
        if (processes != null) {
            row("本进程", processes.processName().isEmpty()
                    ? processes.packageName() : processes.processName());
            row("进程 pid", String.valueOf(processes.pid()));
            List<ProcessPeer> peers = processes.livePeers();
            row("存活进程", peers.size() + " 个");
            row("调试状态", processes.isTarget() ? "调试中（本进程）" : "待命（别的进程在调试）");
            if (peers.size() > 1) {
                action("选择调试进程", () -> host.showProcessPicker(this::rebuild));
            }
            if (!processes.isTarget()) {
                action("改为调试本进程", () -> {
                    processes.claimSelf();
                    rebuild();
                });
            }
        } else {
            row("本进程", "—");
        }
        row("规则", "同一时刻只保留一个 Debug，多进程时需手动选择");

        section("空间");
        row("默认空间", storage.getSpace() == Storage.SPACE_NATIVE ? "Native" : "Java");
        action("切换到 " + (storage.getSpace() == Storage.SPACE_NATIVE ? "Java" : "Native")
                + " 空间", () -> host.showSpace(storage.getSpace() == Storage.SPACE_NATIVE
                ? Storage.SPACE_JAVA : Storage.SPACE_NATIVE));

        section("持久化");
        row("关注的类", storage.getFollowedClasses().size() + " 个");
        row("收藏的方法", storage.getFavoriteMethods().size() + " 个");
        List<StoredMethod> autoHooks = storage.getAutoHookMethods();
        row("自动 Hook", autoHooks.size() + " 个（本次启动已恢复 "
                + countRestored(autoHooks) + " 个）");
        row("存储目录", "plugin-data/boxdebug");
        action("清空自动 Hook 列表", () -> {
            for (StoredMethod method : autoHooks) {
                storage.setAutoHook(method.descriptor, false);
            }
            rebuild();
        });

        section("Native");
        boolean available = NativeBridge.isAvailable();
        row("native 库", available ? "已加载 libboxdebug.so" : "未加载（不支持当前 ABI）");
        row("Hook 槽位", available ? String.valueOf(NativeBridge.maxHooks()) : "—");
        row("已 Hook", nativeDebug.getHooks().size() + " 个");

        section("记录");
        List<SavedAddress> saved = storage.getSavedAddresses();
        row("记录的地址", saved.size() + " 个");
        action("清空记录的地址", () -> {
            for (SavedAddress address : saved) {
                storage.removeAddress(address.address);
            }
            rebuild();
        });
        action("清空 Hook 调用记录", () -> {
            nativeDebug.clearCalls();
            if (hooks != null) {
                hooks.clearCalls();
            }
            rebuild();
        });

        section("说明");
        row("显示浮窗", "音量+ 显示，音量- 隐藏");
        row("Java Hook", "由 LSPlant 提供，见搜索页");
        row("Native Hook", "由自带 Dobby 提供，最多 "
                + (available ? NativeBridge.maxHooks() : 0) + " 个槽位");
    }

    /** 数一下自动 Hook 列表里当前进程已经真的挂上的有几个。 */
    private int countRestored(List<StoredMethod> methods) {
        if (hooks == null) {
            return 0;
        }
        int count = 0;
        for (StoredMethod method : methods) {
            if (hooks.isHooked(method.descriptor)) {
                count++;
            }
        }
        return count;
    }

    private void section(String title) {
        TextView view = Ui.text(context, title, 11, Ui.TEXT_FAINT);
        view.setPadding(0, Ui.dp(context, 14), 0, Ui.dp(context, 6));
        content.addView(view);
    }

    private void row(String label, String value) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 10), Ui.dp(context, 11),
                Ui.dp(context, 10), Ui.dp(context, 11));
        row.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, 0f));

        TextView name = Ui.text(context, label, 13, Ui.TEXT);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView info = Ui.mono(context, value, 11, Ui.TEXT_DIM);
        info.setSingleLine(true);
        info.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        row.addView(info);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = Math.max(1, Ui.dp(context, 1));
        content.addView(row, params);
    }

    private void action(String label, Runnable runnable) {
        TextView button = Ui.button(context, label);
        button.setMinHeight(Ui.dp(context, 42));
        button.setOnClickListener(view -> runnable.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 42));
        params.topMargin = Ui.dp(context, 8);
        content.addView(button, params);
    }

    @Override
    public View getView() {
        return root;
    }
}
