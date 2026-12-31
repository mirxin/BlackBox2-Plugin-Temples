package com.boxdebug.layout;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 通用的「只读信息 + 若干动作按钮」弹层。
 *
 * <p>符号详情、地址详情、hook 详情都复用它，避免为每种实体写一个弹层。</p>
 */
public final class ActionSheet extends FrameLayout implements Sheet {

    /** 一行 label / value。 */
    public static final class Row {
        public final String label;
        public final String value;

        public Row(String label, String value) {
            this.label = label;
            this.value = value == null ? "" : value;
        }
    }

    /** 一个动作按钮。 */
    public static final class Action {
        public final String label;
        public final boolean primary;
        public final Runnable runnable;

        public Action(String label, boolean primary, Runnable runnable) {
            this.label = label;
            this.primary = primary;
            this.runnable = runnable;
        }
    }

    private final Runnable onClose;
    private final List<Action> actions = new ArrayList<>();
    private boolean closed;

    public ActionSheet(Context context, String title, List<Row> rows, List<Action> actions,
                       Runnable onClose) {
        super(context);
        this.onClose = onClose;
        if (actions != null) {
            this.actions.addAll(actions);
        }

        setBackgroundColor(0xCC000000);
        setClickable(true);
        setOnClickListener(view -> close());

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(context, 16), Ui.dp(context, 12),
                Ui.dp(context, 16), Ui.dp(context, 14));
        card.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, Ui.dp(context, 10)));
        card.setClickable(true);
        card.setOnClickListener(view -> {
        });

        int height = Math.min((int) (getResources().getDisplayMetrics().heightPixels * 0.78f),
                Ui.dp(context, 620));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER);
        cardParams.leftMargin = Ui.dp(context, 16);
        cardParams.rightMargin = Ui.dp(context, 16);
        addView(card, cardParams);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = Ui.text(context, title == null ? "" : title, 15, Ui.TEXT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = Ui.text(context, "×", 24, Ui.TEXT_DIM);
        close.setGravity(Gravity.CENTER);
        close.setPadding(Ui.dp(context, 8), 0, Ui.dp(context, 4), 0);
        close.setClickable(true);
        close.setOnClickListener(view -> close());
        header.addView(close);
        card.addView(header);

        card.addView(Ui.divider(context));

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 8));
        if (rows != null) {
            for (Row row : rows) {
                TextView label = Ui.text(context, row.label, 11, Ui.TEXT_FAINT);
                label.setPadding(0, Ui.dp(context, 11), 0, Ui.dp(context, 3));
                content.addView(label);
                TextView value = Ui.mono(context, row.value, 12, Ui.TEXT);
                value.setTextIsSelectable(true);
                value.setLineSpacing(Ui.dp(context, 2), 1f);
                content.addView(value);
            }
        }
        scroll.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (!this.actions.isEmpty()) {
            // 动作可能有七八个（比如值类型选择），单行会被压成一堆细条，所以每行最多三个。
            LinearLayout footer = new LinearLayout(context);
            footer.setOrientation(LinearLayout.VERTICAL);
            LinearLayout row = null;
            for (int i = 0; i < this.actions.size(); i++) {
                if (i % 3 == 0) {
                    row = new LinearLayout(context);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) {
                        rowParams.topMargin = Ui.dp(context, 8);
                    }
                    footer.addView(row, rowParams);
                }
                Action action = this.actions.get(i);
                TextView button = action.primary
                        ? Ui.primaryButton(context, action.label)
                        : Ui.button(context, action.label);
                button.setOnClickListener(view -> {
                    close();
                    if (action.runnable != null) {
                        action.runnable.run();
                    }
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i % 3 > 0) {
                    params.leftMargin = Ui.dp(context, 8);
                }
                if (row != null) {
                    row.addView(button, params);
                }
            }
            card.addView(footer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    public static String hex(long value) {
        return String.format(Locale.US, "0x%x", value);
    }

    @Override
    public View getView() {
        return this;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (getParent() instanceof ViewGroup) {
            ((ViewGroup) getParent()).removeView(this);
        }
        if (onClose != null) {
            onClose.run();
        }
    }
}
