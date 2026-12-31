package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.boxdebug.core.ProcessPeer;
import com.boxdebug.core.ProcessRegistry;

import java.util.List;

/**
 * 进程选择器：访客应用同时跑着多个进程时，让用户挑一个作为唯一的调试目标。
 *
 * <p>插件在每个访客进程里都会初始化，但同一时刻只应该有一个 Debug 存在——否则会看到好几个
 * 浮窗、状态文件互相覆盖。这里列出 {@link ProcessRegistry} 看到的存活进程（自己永远排在第一
 * 位），用户选中哪一个，{@code target.json} 就指向哪一个，其余进程安静退场。</p>
 */
public final class ProcessPickerSheet extends FrameLayout implements Sheet {

    /** 用户选完 / 关掉之后的回调。 */
    public interface Callback {
        void onDone();
    }

    private final ProcessRegistry processes;
    private final Callback callback;
    private final LinearLayout listContent;
    private final TextView hint;
    private boolean closed;

    public ProcessPickerSheet(Context context, ProcessRegistry processes,
                              List<ProcessPeer> peers, Callback callback) {
        super(context);
        this.processes = processes;
        this.callback = callback;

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

        int height = Math.min((int) (getResources().getDisplayMetrics().heightPixels * 0.7f),
                Ui.dp(context, 560));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER);
        cardParams.leftMargin = Ui.dp(context, 16);
        cardParams.rightMargin = Ui.dp(context, 16);
        addView(card, cardParams);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(context, "选择调试进程", 15, Ui.TEXT);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = Ui.text(context, "×", 24, Ui.TEXT_DIM);
        close.setGravity(Gravity.CENTER);
        close.setPadding(Ui.dp(context, 8), 0, Ui.dp(context, 4), 0);
        close.setClickable(true);
        close.setOnClickListener(view -> close());
        header.addView(close);
        card.addView(header);

        hint = Ui.text(context, "", 11, Ui.TEXT_FAINT);
        hint.setPadding(0, Ui.dp(context, 6), 0, Ui.dp(context, 6));
        card.addView(hint);

        card.addView(Ui.divider(context));

        ScrollView scroll = new ScrollView(context);
        listContent = new LinearLayout(context);
        listContent.setOrientation(LinearLayout.VERTICAL);
        listContent.setPadding(0, Ui.dp(context, 6), 0, 0);
        scroll.addView(listContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bind(peers);
    }

    private void bind(List<ProcessPeer> peers) {
        listContent.removeAllViews();
        String target = processes.targetInstance();
        if (peers == null || peers.isEmpty()) {
            hint.setText("没有看到其他进程");
            return;
        }
        if (peers.size() == 1) {
            hint.setText("当前只有一个进程，自动作为调试目标");
        } else {
            hint.setText("共 " + peers.size() + " 个进程，同一时刻只保留一个 Debug");
        }
        for (ProcessPeer peer : peers) {
            listContent.addView(row(peer, peer.instanceId.equals(target),
                    peer.instanceId.equals(processes.instanceId())));
        }
    }

    private View row(ProcessPeer peer, boolean selected, boolean self) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Ui.dp(getContext(), 10), Ui.dp(getContext(), 10),
                Ui.dp(getContext(), 10), Ui.dp(getContext(), 10));
        row.setBackground(Ui.selectable(selected ? Ui.SURFACE_2 : Ui.SURFACE,
                Ui.SURFACE_2, Ui.STROKE, 0f));
        row.setClickable(true);

        LinearLayout line = new LinearLayout(getContext());
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = Ui.text(getContext(), peer.title(), 13, selected ? Ui.TEXT : Ui.TEXT_DIM);
        if (selected) {
            name.setTypeface(name.getTypeface(), Typeface.BOLD);
        }
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        line.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            line.addView(Ui.text(getContext(), "调试中", 11, Ui.TEXT));
        } else if (self) {
            line.addView(Ui.text(getContext(), "本进程", 11, Ui.TEXT_FAINT));
        }
        row.addView(line);

        TextView summary = Ui.mono(getContext(), peer.summary(), 10, Ui.TEXT_FAINT);
        summary.setSingleLine(true);
        summary.setPadding(0, Ui.dp(getContext(), 3), 0, 0);
        row.addView(summary);

        row.setOnClickListener(view -> {
            processes.selectTarget(peer.instanceId);
            processes.clearChoicePending();
            close();
        });

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = Math.max(1, Ui.dp(getContext(), 1));
        row.setLayoutParams(params);
        return row;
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
        if (callback != null) {
            callback.onDone();
        }
    }
}
