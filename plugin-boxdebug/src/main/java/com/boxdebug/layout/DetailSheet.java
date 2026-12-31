package com.boxdebug.layout;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.boxdebug.core.HookRecord;
import com.boxdebug.core.HookRegistry;
import com.boxdebug.core.Storage;

import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;

/** 方法 / 字段详情面板：签名、所属类、关注、Hook。 */
public final class DetailSheet extends FrameLayout implements Sheet {

    private final Storage storage;
    private final HookRegistry hooks;
    private final MethodData methodData;
    private final FieldData fieldData;
    private final String className;
    private final Runnable onClose;
    private final String hookKey;

    private final TextView followButton;
    private final TextView favoriteButton;
    private final TextView hookButton;
    private final TextView hookStatus;
    private final HookRegistry.Listener hookListener;
    private final Storage.Listener storageListener;
    private boolean closed;

    public DetailSheet(Context context, Storage storage, HookRegistry hooks,
                       MethodData methodData, FieldData fieldData, String className,
                       Runnable onClose) {
        super(context);
        this.storage = storage;
        this.hooks = hooks;
        this.methodData = methodData;
        this.fieldData = fieldData;
        this.className = className;
        this.onClose = onClose;
        this.hookKey = methodData != null ? methodData.getDescriptor() : null;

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

        int height = Math.min((int) (getResources().getDisplayMetrics().heightPixels * 0.8f),
                Ui.dp(context, 660));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER);
        cardParams.leftMargin = Ui.dp(context, 16);
        cardParams.rightMargin = Ui.dp(context, 16);
        addView(card, cardParams);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(context, methodData != null ? "方法详情" : "字段详情", 15,
                Ui.TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0,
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
        scroll.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        section(context, content, "所属类", className, false);
        if (methodData != null) {
            section(context, content, "签名", methodData.toString(), true);
            section(context, content, "描述符", methodData.getDescriptor(), true);
            section(context, content, "返回类型", methodData.getReturnTypeName(), true);
            section(context, content, "参数", TextUtils.join(", ",
                    methodData.getParamTypeNames()), true);
        } else {
            section(context, content, "签名", fieldData.toString(), true);
            section(context, content, "描述符", fieldData.getDescriptor(), true);
            section(context, content, "字段类型", fieldData.getTypeName(), true);
        }

        if (methodData != null) {
            TextView statusLabel = Ui.text(context, "Hook 状态", 11, Ui.TEXT_FAINT);
            statusLabel.setPadding(0, Ui.dp(context, 12), 0, Ui.dp(context, 3));
            content.addView(statusLabel);
            hookStatus = Ui.text(context, "", 12, Ui.TEXT);
            content.addView(hookStatus);
        } else {
            hookStatus = null;
        }

        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        followButton = Ui.button(context, "");
        followButton.setOnClickListener(view -> {
            storage.toggleFollowed(this.className);
            refreshFollow();
        });
        footer.addView(followButton, weighted(context, 1f));

        if (methodData != null) {
            // 方法级别的收藏：只收藏不 Hook，方便下次启动后从收藏页找回来再决定。
            favoriteButton = Ui.button(context, "");
            favoriteButton.setOnClickListener(view -> {
                storage.toggleMethodFavorite(methodData);
                refreshFavorite();
                refreshHook();
            });
            LinearLayout.LayoutParams favoriteParams = weighted(context, 1f);
            favoriteParams.leftMargin = Ui.dp(context, 8);
            footer.addView(favoriteButton, favoriteParams);

            hookButton = Ui.primaryButton(context, "Hook");
            hookButton.setOnClickListener(view -> hookOrUnhook());
            LinearLayout.LayoutParams params = weighted(context, 1f);
            params.leftMargin = Ui.dp(context, 8);
            footer.addView(hookButton, params);
        } else {
            favoriteButton = null;
            hookButton = null;
        }
        card.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        hookListener = new HookRegistry.Listener() {
            @Override
            public void onHooksChanged() {
                refreshHook();
            }

            @Override
            public void onCallAdded(HookRecord record) {
            }
        };
        hooks.addListener(hookListener);
        storageListener = new Storage.Listener() {
            @Override
            public void onFollowedClassesChanged() {
                refreshFollow();
            }

            @Override
            public void onStoredMethodsChanged() {
                refreshFavorite();
                refreshHook();
            }
        };
        storage.addListener(storageListener);
        refreshFollow();
        refreshFavorite();
        refreshHook();
    }

    private void hookOrUnhook() {
        if (methodData == null) {
            return;
        }
        try {
            if (hooks.isHooked(hookKey)) {
                hooks.unhook(hookKey);
            } else {
                hooks.hook(methodData);
            }
        } catch (Throwable error) {
            if (hookStatus != null) {
                String message = error.getMessage();
                hookStatus.setText("Hook 失败: "
                        + (message == null || message.isEmpty()
                        ? error.getClass().getSimpleName() : message));
            }
            // 失败信息要留在界面上，不能被 refreshHook 的“未 Hook”覆盖。
            return;
        }
        refreshHook();
    }

    private void refreshFavorite() {
        if (favoriteButton == null || hookKey == null) {
            return;
        }
        boolean favorite = storage.isMethodFavorite(hookKey);
        favoriteButton.setText(favorite ? "取消收藏" : "收藏方法");
    }

    private void refreshFollow() {
        boolean followed = storage.isFollowed(className);
        followButton.setText(followed ? "取消关注" : "关注类");
    }

    private void refreshHook() {
        if (methodData == null || hookStatus == null || hookButton == null) {
            return;
        }
        boolean hooked = hooks.isHooked(hookKey);
        boolean autoHook = storage.isAutoHook(hookKey);
        String status;
        if (hooked) {
            status = autoHook
                    ? "已 Hook，下次启动自动恢复；可在日志页查看调用"
                    : "已 Hook，可在日志页查看调用";
        } else {
            status = autoHook ? "未 Hook（下次启动会尝试恢复）" : "未 Hook";
        }
        hookStatus.setText(status);
        hookButton.setText(hooked ? "取消 Hook" : "Hook");
        if (hooked) {
            hookButton.setTextColor(Ui.TEXT);
            hookButton.setBackground(Ui.selectable(Ui.SURFACE, Ui.SURFACE_2, Ui.STROKE,
                    Ui.dp(getContext(), 5)));
        } else {
            hookButton.setTextColor(0xFF080808);
            hookButton.setBackground(Ui.selectable(Ui.TEXT, 0xFFD0D0D0, Ui.TEXT,
                    Ui.dp(getContext(), 5)));
        }
    }

    private static void section(Context context, LinearLayout parent, String label,
                                String value, boolean mono) {
        TextView labelView = Ui.text(context, label, 11, Ui.TEXT_FAINT);
        labelView.setPadding(0, Ui.dp(context, 12), 0, Ui.dp(context, 3));
        parent.addView(labelView);
        TextView valueView = mono
                ? Ui.mono(context, value == null ? "" : value, 12, Ui.TEXT)
                : Ui.text(context, value == null ? "" : value, 12, Ui.TEXT);
        valueView.setTextIsSelectable(true);
        valueView.setLineSpacing(Ui.dp(context, 2), 1f);
        parent.addView(valueView);
    }

    private static LinearLayout.LayoutParams weighted(Context context, float weight) {
        return new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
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
        hooks.removeListener(hookListener);
        storage.removeListener(storageListener);
        if (getParent() instanceof ViewGroup) {
            ((ViewGroup) getParent()).removeView(this);
        }
        if (onClose != null) {
            onClose.run();
        }
    }
}
