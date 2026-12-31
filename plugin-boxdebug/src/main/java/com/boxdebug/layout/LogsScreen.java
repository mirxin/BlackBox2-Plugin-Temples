package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.boxdebug.core.CallEntry;
import com.boxdebug.core.HookRecord;
import com.boxdebug.core.HookRegistry;

import java.util.ArrayList;
import java.util.List;

/** 日志页：已 Hook 方法 -> 调用记录 -> 参数与调用堆栈。 */
public final class LogsScreen implements Screen {

    /** 调用记录列表里参数预览的字符上限。 */
    private static final int PREVIEW_LENGTH = 120;

    private enum Mode {
        METHODS, CALLS
    }

    private final Context context;
    private final HookRegistry hooks;
    private final ScreenHost host;

    private final LinearLayout root;
    private final TextView back;
    private final TextView title;
    private final TextView empty;
    private final ListView list;
    private final MethodAdapter methodAdapter;
    private final CallAdapter callAdapter;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshRunnable = this::refreshNow;

    private Mode mode = Mode.METHODS;
    private HookRecord selected;

    private final HookRegistry.Listener hookListener = new HookRegistry.Listener() {
        @Override
        public void onHooksChanged() {
            if (mode == Mode.CALLS && selected != null && !hooks.isHooked(selected.key)) {
                showMethods();
            } else {
                scheduleRefresh();
            }
        }

        @Override
        public void onCallAdded(HookRecord record) {
            if (mode == Mode.METHODS || (mode == Mode.CALLS && record == selected)) {
                scheduleRefresh();
            }
        }
    };

    public LogsScreen(Context context, HookRegistry hooks, ScreenHost host) {
        this.context = context;
        this.hooks = hooks;
        this.host = host;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Ui.BAR);
        header.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        header.setMinimumHeight(Ui.dp(context, 44));

        back = Ui.text(context, "‹ 返回", 13, Ui.TEXT_DIM);
        back.setPadding(0, Ui.dp(context, 8), Ui.dp(context, 10), Ui.dp(context, 8));
        back.setClickable(true);
        back.setOnClickListener(view -> showMethods());
        back.setVisibility(View.GONE);
        header.addView(back);

        title = Ui.text(context, "日志", 14, Ui.TEXT);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 44)));

        FrameLayout body = new FrameLayout(context);
        list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setBackgroundColor(Ui.BG);
        list.setCacheColorHint(Color.TRANSPARENT);
        methodAdapter = new MethodAdapter();
        callAdapter = new CallAdapter();
        list.setAdapter(methodAdapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (mode == Mode.METHODS) {
                HookRecord record = methodAdapter.getItem(position);
                if (record != null) {
                    showCalls(record);
                }
            } else {
                CallEntry entry = callAdapter.getItem(position);
                if (entry != null) {
                    host.showInfo("调用详情", "参数\n" + entry.argsText
                            + "\n\n线程  " + entry.threadName
                            + "\n时间  " + entry.timeText
                            + "\n\n调用堆栈\n" + entry.stackText);
                }
            }
        });
        body.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = Ui.text(context, "", 12, Ui.TEXT_FAINT);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        body.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        hooks.addListener(hookListener);
    }

    private void showMethods() {
        mode = Mode.METHODS;
        selected = null;
        back.setVisibility(View.GONE);
        title.setText("日志");
        list.setAdapter(methodAdapter);
        refreshNow();
    }

    private void showCalls(HookRecord record) {
        mode = Mode.CALLS;
        selected = record;
        back.setVisibility(View.VISIBLE);
        title.setText(record.displayName());
        list.setAdapter(callAdapter);
        refreshNow();
    }

    private void scheduleRefresh() {
        handler.removeCallbacks(refreshRunnable);
        handler.postDelayed(refreshRunnable, 100);
    }

    private void refreshNow() {
        if (mode == Mode.METHODS) {
            List<HookRecord> records = hooks.getHooks();
            methodAdapter.setRecords(records);
            empty.setText("暂无 Hook 方法");
            boolean isEmpty = records.isEmpty();
            empty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
            list.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        } else {
            if (selected == null) {
                showMethods();
                return;
            }
            List<CallEntry> calls = selected.snapshotCalls();
            callAdapter.setCalls(calls);
            empty.setText("暂无调用记录");
            boolean isEmpty = calls.isEmpty();
            empty.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
            list.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        }
    }

    @Override
    public View getView() {
        return root;
    }

    @Override
    public void onShown() {
        if (mode == Mode.CALLS && (selected == null || !hooks.isHooked(selected.key))) {
            showMethods();
        } else {
            refreshNow();
        }
    }

    @Override
    public boolean onBack() {
        if (mode == Mode.CALLS) {
            showMethods();
            return true;
        }
        return false;
    }

    private final class MethodAdapter extends BaseAdapter {

        private final List<HookRecord> records = new ArrayList<>();

        void setRecords(List<HookRecord> values) {
            records.clear();
            records.addAll(values);
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return records.size();
        }

        @Override
        public HookRecord getItem(int position) {
            return records.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            HookRecord record = getItem(position);
            return rowView(record.displayName(), record.getCallCount() + " 次调用", "M");
        }
    }

    private final class CallAdapter extends BaseAdapter {

        private final List<CallEntry> calls = new ArrayList<>();

        void setCalls(List<CallEntry> values) {
            calls.clear();
            calls.addAll(values);
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return calls.size();
        }

        @Override
        public CallEntry getItem(int position) {
            return calls.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            CallEntry entry = getItem(position);
            return rowView(entry.timeText + "   Called", preview(entry), "C");
        }

        /**
         * 列表行里放一行参数预览：把 {@link com.boxdebug.core.ArgsFormatter} 打出来的完整参数
         * 压成单行，太长就截断。要看全文点进去有「调用详情」。
         */
        private String preview(CallEntry entry) {
            String args = single(entry.argsText);
            if (args.isEmpty()) {
                return single(entry.threadName);
            }
            if (args.length() > PREVIEW_LENGTH) {
                args = args.substring(0, PREVIEW_LENGTH) + "…";
            }
            return args + "  ·  " + single(entry.threadName);
        }

        /** 换行 / 制表符在单行 TextView 里会撑坏排版，统一压成空格。 */
        private String single(String text) {
            if (text == null || text.isEmpty()) {
                return "";
            }
            StringBuilder builder = new StringBuilder(text.length());
            boolean lastSpace = false;
            for (int i = 0; i < text.length(); i++) {
                char value = text.charAt(i);
                boolean space = value == '\n' || value == '\r' || value == '\t';
                if (space) {
                    if (!lastSpace) {
                        builder.append(' ');
                        lastSpace = true;
                    }
                } else {
                    builder.append(value);
                    lastSpace = false;
                }
            }
            return builder.toString().trim();
        }
    }

    private View rowView(String titleText, String subtitleText, String badgeText) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 12), Ui.dp(context, 10),
                Ui.dp(context, 10), Ui.dp(context, 10));
        row.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, 0f));

        TextView badge = Ui.text(context, badgeText, 11, Ui.TEXT);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.background(Ui.SURFACE_2, 0f));
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                Ui.dp(context, 24), Ui.dp(context, 24));
        badgeParams.rightMargin = Ui.dp(context, 10);
        row.addView(badge, badgeParams);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = Ui.text(context, titleText, 12, Ui.TEXT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        TextView subtitleView = Ui.text(context, subtitleText, 10, Ui.TEXT_FAINT);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView.setPadding(0, Ui.dp(context, 3), 0, 0);
        texts.addView(titleView);
        texts.addView(subtitleView);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chevron = Ui.text(context, "›", 18, Ui.TEXT_FAINT);
        chevron.setPadding(Ui.dp(context, 8), 0, 0, 0);
        row.addView(chevron);
        return row;
    }
}
