package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.boxdebug.core.NativeDebug;
import com.boxdebug.core.NativeHookInfo;
import com.boxdebug.core.SoModule;
import com.boxdebug.core.SoSymbol;
import com.boxdebug.core.ValueType;
import com.boxdebug.nativebridge.NativeBridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * so 库页：模块列表 -> 符号列表。
 *
 * <p>符号列表支持按名字过滤、只看函数、一键 Hook，也可以跳到内存页看该地址附近的内容。</p>
 */
public final class ModulesScreen implements Screen {

    private static final int MAX_SYMBOLS = 20000;

    private final Context context;
    private final NativeDebug nativeDebug;
    private final ScreenHost host;

    private final LinearLayout root;
    private final TextView backButton;
    private final TextView titleView;
    private final TextView refreshButton;
    private final TextView filterButton;
    private final EditText filterInput;
    private final TextView status;
    private final ListView list;
    private final ModuleAdapter moduleAdapter;
    private final SymbolAdapter symbolAdapter;

    private SoModule currentModule;
    private List<SoSymbol> allSymbols = new ArrayList<>();
    private boolean functionsOnly = true;

    public ModulesScreen(Context context, NativeDebug nativeDebug, ScreenHost host) {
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
        backButton.setOnClickListener(view -> showModules());
        header.addView(backButton);

        titleView = Ui.text(context, "so 库", 13, Ui.TEXT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        filterButton = Ui.smallButton(context, "仅函数");
        filterButton.setOnClickListener(view -> {
            functionsOnly = !functionsOnly;
            filterButton.setText(functionsOnly ? "仅函数" : "全部符号");
            applyFilter();
        });
        header.addView(filterButton);

        refreshButton = Ui.smallButton(context, "刷新");
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        refreshParams.leftMargin = Ui.dp(context, 6);
        refreshButton.setOnClickListener(view -> {
            if (currentModule == null) {
                reload();
            } else {
                nativeDebug.clearSymbolCache();
                allSymbols = new ArrayList<>();
                openModule(currentModule);
            }
        });
        header.addView(refreshButton, refreshParams);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 42)));

        filterInput = new EditText(context);
        filterInput.setSingleLine(true);
        filterInput.setTextSize(13);
        filterInput.setTextColor(Ui.TEXT);
        filterInput.setHintTextColor(Ui.TEXT_FAINT);
        filterInput.setHint("按符号名过滤");
        filterInput.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, Ui.dp(context, 5)));
        filterInput.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        filterInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        filterInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        filterInput.setVisibility(View.GONE);
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 40));
        inputParams.leftMargin = Ui.dp(context, 10);
        inputParams.rightMargin = Ui.dp(context, 10);
        inputParams.topMargin = Ui.dp(context, 8);
        root.addView(filterInput, inputParams);
        filterInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });

        status = Ui.text(context, "", 12, Ui.TEXT_DIM);
        status.setPadding(Ui.dp(context, 12), Ui.dp(context, 9),
                Ui.dp(context, 12), Ui.dp(context, 7));
        root.addView(status);

        list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setBackgroundColor(Ui.BG);
        list.setCacheColorHint(Color.TRANSPARENT);
        moduleAdapter = new ModuleAdapter();
        symbolAdapter = new SymbolAdapter();
        list.setAdapter(moduleAdapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (currentModule == null) {
                SoModule module = moduleAdapter.getItem(position);
                if (module != null) {
                    openModule(module);
                }
            } else {
                SoSymbol symbol = symbolAdapter.getItem(position);
                if (symbol != null) {
                    showSymbol(symbol);
                }
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void reload() {
        showModules();
        if (!NativeBridge.isAvailable()) {
            status.setText("native 库未加载，无法浏览 so");
            return;
        }
        status.setText("读取 /proc/self/maps…");
        nativeDebug.refreshModules(modules -> {
            moduleAdapter.setItems(modules);
            status.setText("共 " + modules.size() + " 个模块，点击查看符号");
        });
    }

    private void showModules() {
        hideKeyboard();
        currentModule = null;
        allSymbols = new ArrayList<>();
        symbolAdapter.setItems(new ArrayList<>());
        list.setAdapter(moduleAdapter);
        backButton.setVisibility(View.INVISIBLE);
        filterInput.setVisibility(View.GONE);
        filterButton.setVisibility(View.GONE);
        titleView.setText("so 库");
        status.setText("共 " + moduleAdapter.getCount() + " 个模块");
    }

    private void openModule(SoModule module) {
        currentModule = module;
        list.setAdapter(symbolAdapter);
        backButton.setVisibility(View.VISIBLE);
        filterInput.setVisibility(View.VISIBLE);
        filterInput.setText("");
        filterButton.setVisibility(View.VISIBLE);
        titleView.setText(module.displayName());
        status.setText("读取符号表…");
        nativeDebug.loadSymbols(module, symbols -> {
            if (currentModule != module) {
                return;
            }
            allSymbols = symbols;
            applyFilter();
        });
    }

    private void applyFilter() {
        if (currentModule == null) {
            return;
        }
        String query = filterInput.getText().toString().trim().toLowerCase(Locale.US);
        List<SoSymbol> filtered = new ArrayList<>();
        int functions = 0;
        for (SoSymbol symbol : allSymbols) {
            if (symbol.isFunction()) {
                functions++;
            }
            if (functionsOnly && !symbol.isFunction()) {
                continue;
            }
            if (!query.isEmpty() && !symbol.name.toLowerCase(Locale.US).contains(query)) {
                continue;
            }
            filtered.add(symbol);
            if (filtered.size() >= MAX_SYMBOLS) {
                break;
            }
        }
        symbolAdapter.setItems(filtered);
        status.setText("符号 " + allSymbols.size() + "（函数 " + functions + "）"
                + (filtered.size() != allSymbols.size() ? "   显示 " + filtered.size() : ""));
    }

    private void showSymbol(SoSymbol symbol) {
        List<ActionSheet.Row> rows = new ArrayList<>();
        rows.add(new ActionSheet.Row("符号", symbol.name));
        rows.add(new ActionSheet.Row("地址", symbol.addressText()));
        rows.add(new ActionSheet.Row("类型", symbol.detailText()));
        if (currentModule != null) {
            rows.add(new ActionSheet.Row("模块", currentModule.path));
        }
        boolean hooked = nativeDebug.isHooked(symbol.address);

        List<ActionSheet.Action> actions = new ArrayList<>();
        if (symbol.isFunction()) {
            if (hooked) {
                actions.add(new ActionSheet.Action("取消 Hook", false, () -> unhook(symbol)));
            } else {
                actions.add(new ActionSheet.Action("Hook", true, () -> hook(symbol)));
            }
        }
        actions.add(new ActionSheet.Action("附近内存", false,
                () -> host.openMemory(symbol.address, ValueType.QWORD)));
        host.showSheet(new ActionSheet(context, "符号详情", rows, actions, null));
    }

    private void hook(SoSymbol symbol) {
        String module = currentModule == null ? "" : currentModule.displayName();
        int id = nativeDebug.hook(symbol.address, symbol.name, module);
        if (id < 0) {
            host.showInfo("Hook 失败", "无法在 0x" + Long.toHexString(symbol.address)
                    + " 安装 hook。可能已到上限或该地址不可写。");
            return;
        }
        host.showInfo("已 Hook", symbol.name + "\n在 Native Hook 页查看调用记录。");
    }

    private void unhook(SoSymbol symbol) {
        for (NativeHookInfo hook : nativeDebug.getHooks()) {
            if (hook.target == symbol.address) {
                nativeDebug.unhook(hook.id);
                host.showInfo("已取消 Hook", symbol.name);
                return;
            }
        }
    }

    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) context.getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(filterInput.getWindowToken(), 0);
        }
        filterInput.clearFocus();
    }

    @Override
    public View getView() {
        return root;
    }

    @Override
    public void onShown() {
        if (moduleAdapter.getCount() == 0) {
            reload();
        }
    }

    @Override
    public void onHidden() {
        hideKeyboard();
    }

    @Override
    public boolean onBack() {
        if (currentModule != null) {
            showModules();
            return true;
        }
        return false;
    }

    private final class ModuleAdapter extends BaseAdapter {

        private final List<SoModule> items = new ArrayList<>();

        void setItems(List<SoModule> modules) {
            items.clear();
            if (modules != null) {
                items.addAll(modules);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public SoModule getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            SoModule module = getItem(position);
            holder.title.setText(module.displayName());
            holder.subtitle.setText(module.rangeText() + "   " + module.sizeText()
                    + (module.path.isEmpty() ? "" : "   " + module.path));
            holder.badge.setVisibility(View.INVISIBLE);
            return holder.row;
        }
    }

    private final class SymbolAdapter extends BaseAdapter {

        private final List<SoSymbol> items = new ArrayList<>();

        void setItems(List<SoSymbol> symbols) {
            items.clear();
            if (symbols != null) {
                items.addAll(symbols);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public SoSymbol getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            SoSymbol symbol = getItem(position);
            holder.title.setText(symbol.name);
            holder.subtitle.setText(symbol.addressText() + "   " + symbol.detailText());
            holder.badge.setText(symbol.isFunction() ? "F" : "D");
            holder.badge.setVisibility(View.VISIBLE);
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

            TextView chevron = Ui.text(context, "›", 18, Ui.TEXT_FAINT);
            chevron.setPadding(Ui.dp(context, 8), 0, 0, 0);
            row.addView(chevron);

            RowHolder holder = new RowHolder(row, badge, title, subtitle);
            row.setTag(holder);
            return holder;
        }
    }
}
