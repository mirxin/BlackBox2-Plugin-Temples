package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 通用的只读信息弹层，例如调用堆栈。 */
public final class InfoSheet extends FrameLayout implements Sheet {

    private final Runnable onClose;
    private boolean closed;

    public InfoSheet(Context context, String title, String body, Runnable onClose) {
        super(context);
        this.onClose = onClose;
        setBackgroundColor(0xCC000000);
        setClickable(true);
        setOnClickListener(view -> close());

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(context, 16), Ui.dp(context, 12),
                Ui.dp(context, 16), Ui.dp(context, 16));
        card.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, Ui.dp(context, 10)));
        card.setClickable(true);
        card.setOnClickListener(view -> {
        });

        int height = Math.min((int) (getResources().getDisplayMetrics().heightPixels * 0.8f),
                Ui.dp(context, 640));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER);
        cardParams.leftMargin = Ui.dp(context, 16);
        cardParams.rightMargin = Ui.dp(context, 16);
        addView(card, cardParams);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = Ui.text(context, title, 15, Ui.TEXT);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = Ui.text(context, "×", 24, Ui.TEXT_DIM);
        close.setGravity(Gravity.CENTER);
        close.setPadding(Ui.dp(context, 8), 0, Ui.dp(context, 4), 0);
        close.setClickable(true);
        close.setOnClickListener(view -> close());
        header.addView(close);
        card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(Ui.divider(context), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.7f))));

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        TextView bodyView = Ui.mono(context, body == null || body.isEmpty() ? "(空)" : body,
                12, Ui.TEXT);
        bodyView.setTextIsSelectable(true);
        bodyView.setLineSpacing(Ui.dp(context, 2), 1f);
        bodyView.setPadding(0, Ui.dp(context, 12), 0, 0);
        scroll.addView(bodyView);
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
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
