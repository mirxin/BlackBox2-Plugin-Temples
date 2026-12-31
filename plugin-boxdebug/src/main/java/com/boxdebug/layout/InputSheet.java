package com.boxdebug.layout;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 需要用户输入一行文字的弹层（写值、改备注、跳转地址）。
 *
 * <p>和 {@link ActionSheet} 一样是盖在面板上的卡片，只是主体换成输入框。</p>
 */
public final class InputSheet extends FrameLayout implements Sheet {

    public interface OnConfirm {
        void onConfirm(String text);
    }

    private final Runnable onClose;
    private boolean closed;

    public InputSheet(Context context, String title, String hint, String initial,
                      OnConfirm onConfirm, Runnable onClose) {
        super(context);
        this.onClose = onClose;

        setBackgroundColor(0xCC000000);
        setClickable(true);
        setOnClickListener(view -> close());

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, Ui.dp(context, 10)));
        card.setPadding(Ui.dp(context, 14), Ui.dp(context, 14),
                Ui.dp(context, 14), Ui.dp(context, 12));
        card.setClickable(true);

        TextView titleView = Ui.text(context, title, 15, Ui.TEXT);
        card.addView(titleView);

        final EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setTextSize(14);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.TEXT_FAINT);
        input.setHint(hint == null ? "" : hint);
        input.setText(initial == null ? "" : initial);
        input.setBackground(Ui.background(Ui.SURFACE_2, Ui.STROKE, Ui.dp(context, 5)));
        input.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 44));
        inputParams.topMargin = Ui.dp(context, 12);
        card.addView(input, inputParams);

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsParams.topMargin = Ui.dp(context, 12);

        TextView cancel = Ui.button(context, "取消");
        cancel.setMinHeight(Ui.dp(context, 40));
        cancel.setOnClickListener(view -> close());
        buttons.addView(cancel, new LinearLayout.LayoutParams(
                0, Ui.dp(context, 40), 1f));

        TextView confirm = Ui.primaryButton(context, "确定");
        confirm.setMinHeight(Ui.dp(context, 40));
        confirm.setOnClickListener(view -> {
            String text = input.getText().toString();
            Runnable action = () -> {
                if (onConfirm != null) {
                    onConfirm.onConfirm(text);
                }
            };
            close();
            action.run();
        });
        LinearLayout.LayoutParams confirmParams = new LinearLayout.LayoutParams(
                0, Ui.dp(context, 40), 1f);
        confirmParams.leftMargin = Ui.dp(context, 8);
        buttons.addView(confirm, confirmParams);

        card.addView(buttons, buttonsParams);

        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.gravity = Gravity.CENTER;
        cardParams.leftMargin = Ui.dp(context, 20);
        cardParams.rightMargin = Ui.dp(context, 20);
        addView(card, cardParams);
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

    @Override
    public View getView() {
        return this;
    }
}
