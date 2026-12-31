package com.blackbox.plugin.xposed.manage;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 作用域选择界面。
 *
 * <p>老版本只有一个多行输入框让人手敲包名，既容易打错，也不知道设备上装了什么。
 * 这里改成三层：</p>
 * <ol>
 *   <li><b>选中的应用</b>：当前作用域命中的已有应用，逐行取消。</li>
 *   <li><b>BlackBox 内的应用列表</b>：勾选即可加入；模块 dex 里引用到的目标打「推荐」标签。</li>
 *   <li><b>手动输入</b>：支持 {@code *} 通配与 {@code com.example.*} 前缀。</li>
 * </ol>
 *
 * <p>回写仍交给 {@link XposedModuleManager#setModuleScope}，界面不碰 config.json；
 * 进程维度（{@code processes}）保持原样不动。</p>
 */
public final class ScopePickerDialog {

    private final Activity activity;
    private final XposedModuleEntry module;
    private final List<VirtualAppScanner.AppEntry> apps;
    private final ScopeAdvisor.Suggestion suggestion;
    private final Set<String> selected = new HashSet<>();

    private EditText manualEditor;
    private LinearLayout appsContainer;

    private ScopePickerDialog(Activity activity, XposedModuleEntry module,
                              List<VirtualAppScanner.AppEntry> apps,
                              ScopeAdvisor.Suggestion suggestion) {
        this.activity = activity;
        this.module = module;
        this.apps = apps;
        this.suggestion = suggestion;
    }

    /**
     * 弹出作用域选择界面。
     *
     * @param onApplied 保存成功后回调（用于刷新列表并弹提示）
     */
    public static void show(Activity activity, XposedModuleEntry module, Runnable onApplied) {
        List<VirtualAppScanner.AppEntry> apps = VirtualAppScanner.scan(activity);
        ScopeAdvisor.Suggestion suggestion = ScopeAdvisor.suggest(module.getApkFile(), apps);
        new ScopePickerDialog(activity, module, apps, suggestion).showDialog(onApplied);
    }

    private void showDialog(final Runnable onApplied) {
        loadCurrentSelection();

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(8), pad, 0);

        TextView hint = new TextView(activity);
        hint.setText("勾选要生效的访客应用（BlackBox 内已安装）。不选任何一项表示全部应用。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        root.addView(hint);

        manualEditor = buildEditor();
        manualEditor.setText(joinCustomEntries());
        manualEditor.setHint("也可以手动输入包名，一行一个；支持 * 与 com.example.*");
        root.addView(manualEditor, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView header = new TextView(activity);
        header.setText(appsHeaderText());
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.setPadding(0, dp(12), 0, dp(4));
        root.addView(header);

        ScrollView scrollView = new ScrollView(activity);
        appsContainer = new LinearLayout(activity);
        appsContainer.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(appsContainer, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(240)));

        rebuildAppRows();

        new AlertDialog.Builder(activity)
                .setTitle("作用域：" + module.getId())
                .setView(root)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton("全部应用", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        apply(activity, new ArrayList<String>(), onApplied);
                    }
                })
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        apply(activity, collectEntries(), onApplied);
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------
    // 数据
    // ------------------------------------------------------------------

    /** 读当前 scope：能对上列表里的应用的进勾选集合，其余进手动输入框。 */
    private void loadCurrentSelection() {
        List<String> configured;
        try {
            configured = XposedModuleManager.getScopePackages(module.getId());
        } catch (IOException | RuntimeException e) {
            configured = new ArrayList<>();
        }
        Set<String> installed = new HashSet<>();
        for (VirtualAppScanner.AppEntry app : apps) {
            installed.add(app.getPackageName());
        }
        selected.clear();
        for (String packageName : configured) {
            if (packageName == null || packageName.trim().isEmpty()) {
                continue;
            }
            String name = packageName.trim();
            if (installed.contains(name)) {
                selected.add(name);
            }
        }
    }

    /** 手动输入框的初值：配置里那些不在列表里的条目（通配符 / 本机没装过的包名）。 */
    private String joinCustomEntries() {
        List<String> configured;
        try {
            configured = XposedModuleManager.getScopePackages(module.getId());
        } catch (IOException | RuntimeException e) {
            return "";
        }
        Set<String> installed = new HashSet<>();
        for (VirtualAppScanner.AppEntry app : apps) {
            installed.add(app.getPackageName());
        }
        StringBuilder builder = new StringBuilder();
        for (String packageName : configured) {
            if (packageName == null || packageName.trim().isEmpty()) {
                continue;
            }
            String name = packageName.trim();
            if (installed.contains(name)) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(name);
        }
        return builder.toString();
    }

    /** 最终写回的作用域条目 = 勾选的应用 + 手动输入的非空行。 */
    private List<String> collectEntries() {
        List<String> result = new ArrayList<>(selected);
        if (manualEditor != null) {
            for (String line : manualEditor.getText().toString().split("\\r?\\n")) {
                String name = line.trim();
                if (!name.isEmpty() && !result.contains(name)) {
                    result.add(name);
                }
            }
        }
        return result;
    }

    private void apply(Activity activity, List<String> packages, Runnable onApplied) {
        try {
            // 进程维度界面不编辑，原样带回去
            List<String> processes = XposedModuleManager.getScopeProcesses(module.getId());
            XposedModuleManager.setModuleScope(module.getId(), packages, processes);
            if (onApplied != null) {
                onApplied.run();
            }
        } catch (IOException | RuntimeException e) {
            String message = e.getMessage();
            new AlertDialog.Builder(activity)
                    .setTitle("保存失败")
                    .setMessage(message == null || message.isEmpty()
                            ? e.getClass().getSimpleName() : message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        }
    }

    // ------------------------------------------------------------------
    // 列表渲染
    // ------------------------------------------------------------------

    private void rebuildAppRows() {
        appsContainer.removeAllViews();
        if (apps.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("BlackBox 里还没有安装应用，请先在「应用」页导入，或在上面的输入框手动填写包名。");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            appsContainer.addView(empty);
            return;
        }
        for (final VirtualAppScanner.AppEntry app : apps) {
            appsContainer.addView(buildAppRow(app));
        }
    }

    private View buildAppRow(final VirtualAppScanner.AppEntry app) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        final CheckBox checkbox = new CheckBox(activity);
        checkbox.setChecked(selected.contains(app.getPackageName()));
        checkbox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (checkbox.isChecked()) {
                    selected.add(app.getPackageName());
                } else {
                    selected.remove(app.getPackageName());
                }
            }
        });
        row.addView(checkbox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(activity);
        label.setText(app.getLabel());
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        titleRow.addView(label);

        if (suggestion.contains(app.getPackageName())) {
            titleRow.addView(buildRecommendedTag());
        }
        if (!app.isApkPresent()) {
            titleRow.addView(buildMissingTag());
        }
        texts.addView(titleRow);

        TextView packageName = new TextView(activity);
        packageName.setText(app.getPackageName());
        packageName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        texts.addView(packageName);

        String reason = suggestion.getReason(app.getPackageName());
        if (reason != null) {
            TextView reasonView = new TextView(activity);
            reasonView.setText(reason);
            reasonView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            texts.addView(reasonView);
        }

        LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        textsParams.leftMargin = dp(4);
        row.addView(texts, textsParams);

        // 点整行也能切换，避免只有小方块可点
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !checkbox.isChecked();
                checkbox.setChecked(next);
                if (next) {
                    selected.add(app.getPackageName());
                } else {
                    selected.remove(app.getPackageName());
                }
            }
        });
        return row;
    }

    private TextView buildRecommendedTag() {
        TextView tag = new TextView(activity);
        tag.setText(" 推荐 ");
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tag.setTypeface(Typeface.DEFAULT_BOLD);
        tag.setPadding(dp(6), 0, dp(6), 0);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(6);
        tag.setLayoutParams(params);
        return tag;
    }

    /** 引用安装（系统应用）没有 base.apk 副本，标出来，避免用户以为是导入失败。 */
    private TextView buildMissingTag() {
        TextView tag = new TextView(activity);
        tag.setText(" 无副本 ");
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tag.setPadding(dp(6), 0, dp(6), 0);
        return tag;
    }

    private String appsHeaderText() {
        if (suggestion.isEmpty()) {
            return "BlackBox 内应用（" + apps.size() + "）";
        }
        int recommended = 0;
        for (VirtualAppScanner.AppEntry app : apps) {
            if (suggestion.contains(app.getPackageName())) {
                recommended++;
            }
        }
        return "BlackBox 内应用（" + apps.size() + "），其中推荐 " + recommended + " 个";
    }

    // ------------------------------------------------------------------
    // 控件
    // ------------------------------------------------------------------

    /**
     * 多行输入框的公共样式。
     *
     * <p>关键在于<b>不加左右 padding</b>：{@code EditText} 的下划线是按控件自身边界画的，
     * 手动加 padding 只会把文字推离下划线，看起来像「横线位置错了」。让控件自己决定
     * 内部留白，再把整块放进带外边距的容器里，才是对齐的做法。</p>
     */
    private EditText buildEditor() {
        EditText editor = new EditText(activity);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        editor.setMinLines(2);
        editor.setGravity(Gravity.TOP | Gravity.START);
        return editor;
    }

    private int dp(int value) {
        return (int) (activity.getResources().getDisplayMetrics().density * value);
    }
}
