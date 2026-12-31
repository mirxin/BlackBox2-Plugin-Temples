package com.blackbox.plugin.xposed;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.blackbox.plugin.xposed.manage.ScopeAdvisor;
import com.blackbox.plugin.xposed.manage.ScopePickerDialog;
import com.blackbox.plugin.xposed.manage.VirtualAppScanner;
import com.blackbox.plugin.xposed.manage.XposedModuleEntry;
import com.blackbox.plugin.xposed.manage.XposedModuleManager;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedBridge;
import xin.micro.blackbox.share.plugins.PluginHost;
import xin.micro.blackbox.share.plugins.PluginUiPage;

/**
 * Xposed 模块管理界面。
 *
 * <p>插件 zip 里只有 {@code classes.dex}（没有资源、没有 Activity 清单项），所以整个
 * 界面<b>纯代码</b>构建：只用 framework 控件（{@code ScrollView}/{@code LinearLayout}/
 * {@code TextView}/{@code Button}/{@code CheckBox}），不依赖 appcompat 的
 * {@code SwitchCompat} 或 RecyclerView —— 那些类在插件里只有 compileOnly 可见，
 * 运行期完全靠宿主提供，能不用就不用。</p>
 *
 * <p>列表每行只保留四样信息：模块 id、APK 名与作用域、API 版本、启用状态。
 * native 库名单与 {@code classes.dex} 状态属于安装期细节，不在这里展示 ——
 * 只在模块本身无效时把失败原因显示出来。</p>
 */
public final class XposedUiPage implements PluginUiPage {

    private final Context hostContext;
    private final List<XposedModuleEntry> modules = new ArrayList<>();

    private LinearLayout listContainer;
    private TextView emptyView;
    private Activity activity;
    private PluginHost host;

    public XposedUiPage(Context hostContext) {
        this.hostContext = hostContext;
    }

    @Override
    public CharSequence getTitle(Context context) {
        return "Xposed 模块";
    }

    @Override
    public void onAttachHost(PluginHost host) {
        this.host = host;
    }

    @Override
    public View createView(Activity activity) {
        this.activity = activity;
        modules.clear();

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        Button addButton = new Button(activity);
        addButton.setText("安装模块 APK");
        addButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickApk();
            }
        });
        actionRow.addView(addButton, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button refreshButton = new Button(activity);
        refreshButton.setText("刷新");
        refreshButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refresh();
            }
        });
        actionRow.addView(refreshButton, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(actionRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        emptyView = new TextView(activity);
        emptyView.setText("尚未安装 Xposed 模块\n点上方「安装模块 APK」加入，或把 APK 直接放到插件数据目录");
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(24), dp(24), dp(24));
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        ScrollView scrollView = new ScrollView(activity);
        listContainer = new LinearLayout(activity);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(listContainer, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        refresh();
        return root;
    }

    // ------------------------------------------------------------------
    // 列表
    // ------------------------------------------------------------------

    /**
     * 重新读配置并重建列表。
     *
     * <p>配置存在但不是合法 JSON 时弹窗提示，而<b>不是</b>静默显示空列表 —— 否则用户会
     * 以为模块都丢了，重新导入反而覆盖掉原来的配置。</p>
     */
    private void refresh() {
        if (listContainer == null) {
            return;
        }
        listContainer.removeAllViews();
        modules.clear();
        try {
            modules.addAll(XposedModuleManager.getModules(hostContext));
        } catch (IOException e) {
            showMessage("配置损坏", "配置文件无法解析：" + messageOf(e)
                    + "\n\n请手工修复或删除后重试。");
        }
        emptyView.setVisibility(modules.isEmpty() ? View.VISIBLE : View.GONE);
        for (final XposedModuleEntry module : modules) {
            listContainer.addView(buildRow(module));
        }
    }

    private View buildRow(final XposedModuleEntry module) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(8), dp(10));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView name = new TextView(activity);
        name.setText(module.getId());
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        texts.addView(name);

        TextView detail = new TextView(activity);
        detail.setText(module.getApkName() + "  作用域：" + module.getScopeText());
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        texts.addView(detail);

        TextView state = new TextView(activity);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        StringBuilder summary = new StringBuilder();
        if (module.getApiVersionText() != null) {
            summary.append(module.getApiVersionText()).append("  ·  ");
        }
        switch (module.getState()) {
            case APK_MISSING:
                summary.append("启用状态未知（APK 缺失）");
                break;
            case INVALID:
                summary.append("模块无效：").append(module.getDetail());
                break;
            case OK:
            default:
                summary.append(module.isEnabled() ? "已启用" : "已停用");
                break;
        }
        state.setText(summary.toString());
        texts.addView(state);

        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        final CheckBox toggle = new CheckBox(activity);
        toggle.setChecked(module.isEnabled());
        // 坏条目不给切换：改了也不会生效，只会让人困惑
        toggle.setEnabled(!module.isBroken());
        toggle.setAlpha(module.isBroken() ? 0.4f : 1f);
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleModule(module, toggle.isChecked());
            }
        });
        row.addView(toggle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDetail(module);
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showRemoveDialog(module);
                return true;
            }
        });
        return row;
    }

    // ------------------------------------------------------------------
    // 安装
    // ------------------------------------------------------------------

    private void pickApk() {
        if (host == null) {
            toast("宿主未就绪，无法打开文件选择器");
            return;
        }
        host.pickFile("*/*", new PluginHost.FilePickCallback() {
            @Override
            public void onPicked(Uri uri) {
                if (uri != null) {
                    askModuleId(uri);
                }
            }
        });
    }

    /** 让用户确认模块 ID：默认取文件名（规整成合法 ID），同名导入即覆盖升级。 */
    private void askModuleId(final Uri uri) {
        String fileName = displayName(uri);
        String suggested = XposedModuleManager.deriveId(fileName);
        if (suggested == null) {
            suggested = "module";
        }
        final EditText editor = buildEditor();
        editor.setInputType(InputType.TYPE_CLASS_TEXT);
        editor.setMinLines(1);
        editor.setText(suggested);
        editor.setSelection(editor.getText().length());

        new AlertDialog.Builder(activity)
                .setTitle("模块 ID")
                .setMessage("给 " + (fileName == null ? "所选文件" : fileName) + " 指定模块 ID。\n"
                        + "只允许英文字母开头，可含字母、数字、. _ -。同名模块会被覆盖。")
                .setView(wrapEditor(editor))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        importModule(uri, editor.getText().toString());
                    }
                })
                .show();
    }

    private void importModule(Uri uri, String rawId) {
        String id = rawId == null ? "" : rawId.trim();
        try {
            if (id.isEmpty()) {
                throw new IOException("模块 ID 不能为空");
            }
            InputStream input = activity.getContentResolver().openInputStream(uri);
            if (input == null) {
                throw new IOException("无法读取所选文件");
            }
            XposedModuleEntry entry = XposedModuleManager.importModule(id, input);
            refresh();
            toast("模块已安装：" + entry.getId() + "，重启虚拟应用后生效");
        } catch (IOException | RuntimeException e) {
            toast("模块安装失败：" + messageOf(e));
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = activity.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.isEmpty()) {
                        return name;
                    }
                }
            }
        } catch (Exception ignored) {
            // 某些 provider 不支持 query，退化成用最后一段路径
        }
        String lastPathSegment = uri.getLastPathSegment();
        return lastPathSegment == null ? null : lastPathSegment;
    }

    // ------------------------------------------------------------------
    // 启用 / 停用 / 删除
    // ------------------------------------------------------------------

    private void toggleModule(XposedModuleEntry module, boolean enabled) {
        try {
            boolean nowEnabled = XposedModuleManager.setModuleEnabled(module.getId(), enabled);
            refresh();
            toast((nowEnabled ? "模块已启用：" : "模块已停用：") + module.getId()
                    + "，重启虚拟应用后生效");
        } catch (IOException | RuntimeException e) {
            refresh();
            toast("切换模块状态失败：" + messageOf(e));
        }
    }

    private void showRemoveDialog(final XposedModuleEntry module) {
        new AlertDialog.Builder(activity)
                .setTitle("删除模块")
                .setMessage("确定删除 " + module.getId() + "？\n对应的 APK 也会一并删除。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        removeModule(module);
                    }
                })
                .show();
    }

    private void removeModule(XposedModuleEntry module) {
        try {
            XposedModuleManager.removeModule(module.getId());
            refresh();
            toast("模块已删除：" + module.getId());
        } catch (IOException | RuntimeException e) {
            toast("删除失败：" + messageOf(e));
        }
    }

    // ------------------------------------------------------------------
    // 详情 / 作用域
    // ------------------------------------------------------------------

    private void showDetail(final XposedModuleEntry module) {
        StringBuilder text = new StringBuilder();
        text.append("ID：").append(module.getId()).append('\n');
        text.append("模块 API：").append(module.getApiVersionText() == null
                ? "未声明" : module.getApiVersionText()).append('\n');
        text.append("框架实现：API ").append(XposedBridge.XPOSED_BRIDGE_VERSION).append('\n');
        text.append("状态：").append(module.isEnabled() ? "已启用" : "已停用").append('\n');
        text.append("作用域：").append(module.getScopeText()).append('\n');
        appendRecommendedApps(text, module);
        text.append("APK：").append(module.getApkName());
        if (module.getApkFile() != null && module.getApkFile().isFile()) {
            text.append("（").append(module.getApkFile().length()).append(" bytes）");
        }
        text.append('\n');
        if (module.getDetail() != null && !module.getDetail().isEmpty()) {
            text.append("问题：").append(module.getDetail()).append('\n');
        }
        text.append("\n排查请抓日志：adb logcat -s BlackBoxXposed");

        final String content = text.toString();
        new AlertDialog.Builder(activity)
                .setTitle(module.getId())
                .setMessage(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton("作用域", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showScopePicker(module);
                    }
                })
                .setPositiveButton(android.R.string.copy, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        copyToClipboard(content);
                    }
                })
                .show();
    }

    /**
     * 把推荐作用域的包名补进详情。
     *
     * <p>作用域选择界面里推荐项只是一行小字，翻完整个列表才能知道有哪些；详情是用户
     * 排查「为什么没生效」时最先打开的地方，所以这里把推荐包名直接列出来 —— 既有推荐
     * 而未配置的，就是最该先试的那几个。列表为空说明模块没声明也没引用任何已装应用
     * （纯 native 模块或目标未导入），此时不给误导性的空标题。</p>
     */
    private void appendRecommendedApps(StringBuilder text, XposedModuleEntry module) {
        // 扫虚拟树 + 读 dex 在 UI 线程上是几十到几百毫秒，只在真的要显示详情时做
        List<VirtualAppScanner.AppEntry> apps = VirtualAppScanner.scan(activity);
        ScopeAdvisor.Suggestion suggestion = ScopeAdvisor.suggest(module.getApkFile(), apps);
        if (suggestion.isEmpty()) {
            return;
        }
        text.append("推荐应用：\n");
        for (VirtualAppScanner.AppEntry app : apps) {
            if (!suggestion.contains(app.getPackageName())) {
                continue;
            }
            text.append("  ").append(app.getPackageName());
            if (!app.getLabel().equals(app.getPackageName())) {
                text.append("（").append(app.getLabel()).append("）");
            }
            text.append('\n');
        }
    }

    private void copyToClipboard(String text) {
        try {
            ClipboardManager clipboard =
                    (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("xposed", text));
                toast("诊断信息已复制");
            }
        } catch (Throwable ignored) {
            // 复制失败不影响看内容
        }
    }

    /** 打开作用域选择界面（BlackBox 内应用 + 手动输入 + 推荐标签）。 */
    private void showScopePicker(XposedModuleEntry module) {
        ScopePickerDialog.show(activity, module, new Runnable() {
            @Override
            public void run() {
                refresh();
                toast("作用域已更新，重启虚拟应用后生效");
            }
        });
    }

    // ------------------------------------------------------------------
    // 杂项
    // ------------------------------------------------------------------

    private void showMessage(String title, String message) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void toast(CharSequence text) {
        if (host != null) {
            host.toast(text);
        } else {
            Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 带容器外边距的输入框。
     *
     * <p>{@code EditText} 的下划线是按控件自身边界画的，给控件本身加左右 padding 只会
     * 把文字推离下划线（老版本就是这样，看起来「横线位置错了」）。正确做法是控件内部
     * 留白交给它自己，边距加在外层容器上。</p>
     */
    private View wrapEditor(EditText editor) {
        FrameLayout container = new FrameLayout(activity);
        int side = dp(20);
        container.setPadding(side, 0, side, 0);
        container.addView(editor, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        return container;
    }

    private EditText buildEditor() {
        EditText editor = new EditText(activity);
        editor.setInputType(InputType.TYPE_CLASS_TEXT);
        editor.setGravity(Gravity.TOP | Gravity.START);
        return editor;
    }

    private int dp(int value) {
        return (int) (hostContext.getResources().getDisplayMetrics().density * value);
    }

    private static String messageOf(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? error.getClass().getSimpleName() : message;
    }
}
