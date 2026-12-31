package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.boxdebug.core.NativeCall;
import com.boxdebug.core.NativeDebug;
import com.boxdebug.core.NativeHookInfo;
import com.boxdebug.core.ValueType;
import com.boxdebug.nativebridge.NativeBridge;

import java.util.ArrayList;
import java.util.List;

/**
 * Native Hook 页：已安装的 hook 列表，点进去看调用记录。
 *
 * <p>和 Java 空间的日志页一样做成两级，只是这里的第一级是 native 地址，
 * 第二级是 x0-x7 与返回值的快照。</p>
 */
public final class NativeHooksScreen implements Screen, NativeDebug.Listener {

    private final Context context;
    private final NativeDebug nativeDebug;
    private final ScreenHost host;

    private final LinearLayout root;
    private final TextView backButton;
    private final TextView titleView;
    private final TextView clearButton;
    private final TextView status;
    private final ListView list;
    private final HookAdapter hookAdapter;
    private final CallAdapter callAdapter;

    private NativeHookInfo currentHook;
    private boolean attached;

    public NativeHooksScreen(Context context, NativeDebug nativeDebug, ScreenHost host) {
        this.context = context;
        this.nativeDebug = nativeDebug;
        this.host = host;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Ui.BAR);
        header.setPadding(Ui.dp(context, 8), 0, Ui.dp(context, 8), 0);

        backButton = Ui.text(context, "‹", 24, Ui.TEXT_DIM);
        backButton.setGravity(Gravity.CENTER);
        backButton.setPadding(Ui.dp(context, 8), 0, Ui.dp(context, 8), Ui.dp(context, 2));
        backButton.setClickable(true);
        backButton.setOnClickListener(view -> showHooks());
        header.addView(backButton);

        titleView = Ui.text(context, "Native Hook", 13, Ui.TEXT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clearButton = Ui.smallButton(context, "清空");
        clearButton.setOnClickListener(view -> {
            if (currentHook == null) {
                nativeDebug.clearCalls();
                refreshHooks();
            } else {
                nativeDebug.clearCalls();
                showCalls(currentHook);
            }
        });
        header.addView(clearButton);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 42)));

        status = Ui.text(context, "", 12, Ui.TEXT_DIM);
        status.setPadding(Ui.dp(context, 12), Ui.dp(context, 10),
                Ui.dp(context, 12), Ui.dp(context, 8));
        root.addView(status);

        list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setBackgroundColor(Ui.BG);
        list.setCacheColorHint(Color.TRANSPARENT);
        hookAdapter = new HookAdapter();
        callAdapter = new CallAdapter();
        list.setAdapter(hookAdapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (currentHook == null) {
                NativeHookInfo info = hookAdapter.getItem(position);
                if (info != null) {
                    showCalls(info);
                }
            } else {
                NativeCall call = callAdapter.getItem(position);
                if (call != null) {
                    showCall(call);
                }
            }
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (currentHook == null) {
                NativeHookInfo info = hookAdapter.getItem(position);
                if (info != null) {
                    confirmUnhook(info);
                    return true;
                }
            }
            return false;
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        backButton.setVisibility(View.INVISIBLE);
    }

    private void showHooks() {
        currentHook = null;
        list.setAdapter(hookAdapter);
        backButton.setVisibility(View.INVISIBLE);
        titleView.setText("Native Hook");
        clearButton.setText("清空");
        refreshHooks();
    }

    private void refreshHooks() {
        List<NativeHookInfo> hooks = nativeDebug.getHooks();
        hookAdapter.setItems(hooks);
        if (hooks.isEmpty()) {
            status.setText("还没有 Hook。去 so 库页选一个函数开始");
        } else {
            status.setText("已 Hook " + hooks.size() + " / " + NativeBridge.maxHooks()
                    + "，长按可取消");
        }
    }

    private void showCalls(NativeHookInfo info) {
        currentHook = info;
        list.setAdapter(callAdapter);
        backButton.setVisibility(View.VISIBLE);
        titleView.setText(info.displayName());
        clearButton.setText("清空调用");
        refreshCalls();
    }

    private void refreshCalls() {
        if (currentHook == null) {
            return;
        }
        List<NativeCall> calls = nativeDebug.getCalls(currentHook.id);
        callAdapter.setItems(calls);
        status.setText(calls.isEmpty()
                ? "暂无调用记录，等目标函数被调用"
                : "共 " + calls.size() + " 条记录（最新在上）");
    }

    private void showCall(NativeCall call) {
        List<ActionSheet.Row> rows = new ArrayList<>();
        rows.add(new ActionSheet.Row("时间", call.timeText()));
        rows.add(new ActionSheet.Row("线程", "TID " + call.tid));
        for (int i = 0; i < call.args.length; i++) {
            rows.add(new ActionSheet.Row("x" + i, ActionSheet.hex(call.args[i])));
        }
        rows.add(new ActionSheet.Row("返回", ActionSheet.hex(call.ret)));
        List<ActionSheet.Action> actions = new ArrayList<>();
        for (int i = 0; i < call.args.length; i++) {
            final long value = call.args[i];
            if (value == 0) {
                continue;
            }
            actions.add(new ActionSheet.Action("x" + i + " 附近内存", false,
                    () -> host.openMemory(value, ValueType.QWORD)));
        }
        host.showSheet(new ActionSheet(context, "调用详情", rows, actions, null));
    }

    private void confirmUnhook(NativeHookInfo info) {
        List<ActionSheet.Row> rows = new ArrayList<>();
        rows.add(new ActionSheet.Row("函数", info.name));
        rows.add(new ActionSheet.Row("模块", info.module));
        rows.add(new ActionSheet.Row("地址", ActionSheet.hex(info.target)));
        rows.add(new ActionSheet.Row("调用次数", String.valueOf(info.calls)));
        List<ActionSheet.Action> actions = new ArrayList<>();
        actions.add(new ActionSheet.Action("取消 Hook", true, () -> {
            nativeDebug.unhook(info.id);
            showHooks();
        }));
        host.showSheet(new ActionSheet(context, "取消 Hook", rows, actions, null));
    }

    @Override
    public View getView() {
        return root;
    }

    @Override
    public void onShown() {
        attached = true;
        nativeDebug.addListener(this);
        showHooks();
    }

    @Override
    public void onHidden() {
        if (attached) {
            attached = false;
            nativeDebug.removeListener(this);
        }
    }

    @Override
    public void onHooksChanged() {
        if (currentHook == null) {
            refreshHooks();
        }
    }

    @Override
    public void onCallsAdded() {
        refreshCalls();
    }

    @Override
    public boolean onBack() {
        if (currentHook != null) {
            showHooks();
            return true;
        }
        return false;
    }

    private final class HookAdapter extends BaseAdapter {

        private final List<NativeHookInfo> items = new ArrayList<>();

        void setItems(List<NativeHookInfo> hooks) {
            items.clear();
            if (hooks != null) {
                items.addAll(hooks);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public NativeHookInfo getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            NativeHookInfo info = getItem(position);
            holder.badge.setText("H");
            holder.title.setText(info.name);
            holder.subtitle.setText(ActionSheet.hex(info.target)
                    + (info.module.isEmpty() ? "" : "   " + info.module)
                    + "   调用 " + info.calls);
            return holder.row;
        }
    }

    private final class CallAdapter extends BaseAdapter {

        private final List<NativeCall> items = new ArrayList<>();

        void setItems(List<NativeCall> calls) {
            items.clear();
            if (calls != null) {
                items.addAll(calls);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public NativeCall getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            NativeCall call = getItem(position);
            holder.badge.setText("");
            holder.badge.setVisibility(View.INVISIBLE);
            holder.title.setText(call.timeText() + "   TID " + call.tid);
            holder.subtitle.setText(call.argsText() + "  →  " + call.retText());
            return holder.row;
        }
    }

    private static final class RowHolder {
        final LinearLayout row;
        final TextView badge;
        final TextView title;
        final TextView subtitle;

        private RowHolder(LinearLayout row, TextView badge, TextView title, TextView subtitle) {
            this.row = row;
            this.badge = badge;
            this.title = title;
            this.subtitle = subtitle;
        }

        static RowHolder obtain(Context context, View convertView) {
            if (convertView != null && convertView.getTag() instanceof RowHolder) {
                RowHolder holder = (RowHolder) convertView.getTag();
                holder.badge.setVisibility(View.VISIBLE);
                return holder;
            }
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(context, 10), Ui.dp(context, 10),
                    Ui.dp(context, 10), Ui.dp(context, 10));
            row.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, 0f));

            TextView badge = Ui.text(context, "", 11, Ui.TEXT);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(Ui.background(Ui.SURFACE_2, 0f));
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                    Ui.dp(context, 24), Ui.dp(context, 24));
            badgeParams.rightMargin = Ui.dp(context, 10);
            row.addView(badge, badgeParams);

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = Ui.text(context, "", 13, Ui.TEXT);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            TextView subtitle = Ui.mono(context, "", 10, Ui.TEXT_DIM);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            subtitle.setPadding(0, Ui.dp(context, 3), 0, 0);
            texts.addView(title);
            texts.addView(subtitle);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            RowHolder holder = new RowHolder(row, badge, title, subtitle);
            row.setTag(holder);
            return holder;
        }
    }
}
