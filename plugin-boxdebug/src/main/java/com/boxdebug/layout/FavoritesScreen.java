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

import com.boxdebug.core.ClassSearch;
import com.boxdebug.core.HookRecord;
import com.boxdebug.core.HookRegistry;
import com.boxdebug.core.Storage;
import com.boxdebug.core.StoredMethod;

import org.luckypray.dexkit.result.MethodData;

import java.util.ArrayList;
import java.util.List;

/**
 * 收藏页：关注的类 + 收藏的方法 + 自动 Hook 的方法。
 *
 * <p>后两个区块来自磁盘（{@link Storage}），所以换进程、重启应用之后依然在。点击时会用
 * {@link ClassSearch} 把描述符重新解析回 {@link MethodData}，再打开方法详情——这也是跨启动恢复
 * Hook 的同一套机制。</p>
 */
public final class FavoritesScreen implements Screen {

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_EMPTY = 1;
    private static final int TYPE_CLASS = 2;
    private static final int TYPE_METHOD = 3;

    /** 区块下标。 */
    private static final int GROUP_FAVORITE = 0;
    private static final int GROUP_AUTO_HOOK = 1;

    private final Context context;
    private final Storage storage;
    private final HookRegistry hooks;
    private final ClassSearch classSearch;
    private final ScreenHost host;

    private final LinearLayout root;
    private final RowAdapter adapter;

    private final Storage.Listener storageListener = new Storage.Listener() {
        @Override
        public void onFollowedClassesChanged() {
            rebuild();
        }

        @Override
        public void onStoredMethodsChanged() {
            rebuild();
        }
    };
    private final HookRegistry.Listener hookListener = new HookRegistry.Listener() {
        @Override
        public void onHooksChanged() {
            rebuild();
        }

        @Override
        public void onCallAdded(HookRecord record) {
        }
    };

    public FavoritesScreen(Context context, Storage storage, HookRegistry hooks,
                           ClassSearch classSearch, ScreenHost host) {
        this.context = context;
        this.storage = storage;
        this.hooks = hooks;
        this.classSearch = classSearch;
        this.host = host;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(context, 12), Ui.dp(context, 10),
                Ui.dp(context, 12), Ui.dp(context, 6));

        TextView title = Ui.text(context, "收藏", 15, Ui.TEXT);
        title.setPadding(0, Ui.dp(context, 2), 0, Ui.dp(context, 2));
        root.addView(title);

        // 每行右侧都有明确按钮，这里只说明一键动作。
        TextView hint = Ui.text(context, "类行「搜索」跳去搜这个类，方法行「Hook」直接挂上", 10, Ui.TEXT_FAINT);
        hint.setPadding(0, 0, 0, Ui.dp(context, 6));
        root.addView(hint);

        ListView list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setBackgroundColor(Ui.BG);
        list.setCacheColorHint(Color.TRANSPARENT);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Row row = adapter.getItem(position);
            if (row.type == TYPE_CLASS) {
                host.openClassSearch(row.className);
            } else if (row.type == TYPE_METHOD) {
                openMethod(row.method);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        storage.addListener(storageListener);
        hooks.addListener(hookListener);
        rebuild();
    }

    /** 把磁盘上的描述符解析回 MethodData，然后打开详情。 */
    private void openMethod(StoredMethod stored) {
        if (stored == null) {
            return;
        }
        // 当前进程已经 Hook 过的话手上就有活的 MethodData，不用再查 dex。
        HookRecord live = hooks.getHook(stored.descriptor);
        if (live != null && live.methodData != null) {
            host.showMethodDetail(live.methodData);
            return;
        }
        if (classSearch == null) {
            host.showInfo("无法打开", "DexKit 不可用，暂时无法解析 " + stored.displayName());
            return;
        }
        classSearch.findMethod(stored.className, stored.descriptor, (methodData, error) -> {
            if (methodData == null) {
                host.showInfo("无法打开", stored.displayName() + "\n\n"
                        + (error == null ? "未知错误" : error));
                return;
            }
            host.showMethodDetail(methodData);
        });
    }

    /** 长按：直接把方法挂上 Hook，不用先进详情页。 */
    private void hookMethod(StoredMethod stored) {
        if (stored == null) {
            return;
        }
        if (hooks.isHooked(stored.descriptor)) {
            host.showInfo("已经 Hook", stored.displayName()
                    + "\n\n本进程正在记录它的调用，可在日志页查看。");
            return;
        }
        // 没 Hook 时 hooks 里没有活的 MethodData，只能按描述符重新解析一次。
        if (classSearch == null) {
            host.showInfo("无法 Hook", "DexKit 不可用，暂时无法解析 " + stored.displayName());
            return;
        }
        classSearch.findMethod(stored.className, stored.descriptor, (methodData, error) -> {
            if (methodData == null) {
                host.showInfo("无法 Hook", stored.displayName() + "\n\n"
                        + (error == null ? "未知错误" : error));
                return;
            }
            hookNow(stored, methodData);
        });
    }

    private void hookNow(StoredMethod stored, MethodData methodData) {
        try {
            hooks.hook(methodData);
            host.showInfo("已 Hook", stored.displayName()
                    + "\n\n可在日志页查看调用；下次启动会自动恢复。");
        } catch (Throwable error) {
            host.showInfo("Hook 失败", stored.displayName() + "\n\n" + error);
        }
    }

    private void rebuild() {
        List<Row> rows = new ArrayList<>();

        List<String> classes = storage.getFollowedClasses();
        rows.add(Row.header("关注的类  " + classes.size()));
        if (classes.isEmpty()) {
            rows.add(Row.empty("暂无关注的类"));
        } else {
            for (String className : classes) {
                rows.add(Row.clazz(className));
            }
        }

        List<StoredMethod> favorites = storage.getFavoriteMethods();
        rows.add(Row.header("收藏的方法  " + favorites.size()));
        if (favorites.isEmpty()) {
            rows.add(Row.empty("暂无收藏的方法，在方法详情里点「收藏方法」"));
        } else {
            for (StoredMethod method : favorites) {
                rows.add(Row.method(GROUP_FAVORITE, method));
            }
        }

        List<StoredMethod> autoHooks = storage.getAutoHookMethods();
        rows.add(Row.header("自动 Hook 的方法  " + autoHooks.size()));
        if (autoHooks.isEmpty()) {
            rows.add(Row.empty("暂无自动 Hook 的方法，Hook 一个方法后会自动记录"));
        } else {
            for (StoredMethod method : autoHooks) {
                rows.add(Row.method(GROUP_AUTO_HOOK, method));
            }
        }
        adapter.setRows(rows);
    }

    @Override
    public View getView() {
        return root;
    }

    @Override
    public void onShown() {
        rebuild();
    }

    private final class RowAdapter extends BaseAdapter {

        private final List<Row> rows = new ArrayList<>();

        void setRows(List<Row> values) {
            rows.clear();
            rows.addAll(values);
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Row getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 4;
        }

        @Override
        public int getItemViewType(int position) {
            return getItem(position).type;
        }

        @Override
        public boolean isEnabled(int position) {
            int type = getItem(position).type;
            return type == TYPE_CLASS || type == TYPE_METHOD;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row row = getItem(position);
            if (row.type == TYPE_HEADER) {
                TextView header = Ui.text(context, row.title, 11, Ui.TEXT_DIM);
                header.setPadding(0, Ui.dp(context, 16), 0, Ui.dp(context, 8));
                return header;
            }
            if (row.type == TYPE_EMPTY) {
                TextView empty = Ui.text(context, row.title, 12, Ui.TEXT_FAINT);
                empty.setPadding(0, Ui.dp(context, 8), 0, Ui.dp(context, 8));
                return empty;
            }

            LinearLayout rowView = new LinearLayout(context);
            rowView.setOrientation(LinearLayout.HORIZONTAL);
            rowView.setGravity(Gravity.CENTER_VERTICAL);
            rowView.setPadding(Ui.dp(context, 10), Ui.dp(context, 10),
                    Ui.dp(context, 8), Ui.dp(context, 10));
            rowView.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, 0f));

            if (row.type == TYPE_CLASS) {
                TextView star = Ui.text(context, "★", 16, Ui.TEXT);
                LinearLayout.LayoutParams starParams = new LinearLayout.LayoutParams(
                        Ui.dp(context, 24), ViewGroup.LayoutParams.WRAP_CONTENT);
                starParams.rightMargin = Ui.dp(context, 8);
                rowView.addView(star, starParams);

                TextView name = Ui.text(context, row.className, 13, Ui.TEXT);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                rowView.addView(name, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView search = Ui.smallButton(context, "搜索");
                search.setOnClickListener(view -> host.openClassSearch(row.className));
                LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                searchParams.rightMargin = Ui.dp(context, 6);
                rowView.addView(search, searchParams);

                TextView action = Ui.smallButton(context, "取消关注");
                action.setOnClickListener(view -> storage.setFollowed(row.className, false));
                rowView.addView(action);
            } else {
                boolean hooked = hooks.isHooked(row.method.descriptor);
                TextView badge = Ui.text(context, hooked ? "H" : "·", 11, Ui.TEXT);
                badge.setGravity(Gravity.CENTER);
                badge.setBackground(Ui.background(Ui.SURFACE_2, 0f));
                LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                        Ui.dp(context, 24), Ui.dp(context, 24));
                badgeParams.rightMargin = Ui.dp(context, 8);
                rowView.addView(badge, badgeParams);

                LinearLayout texts = new LinearLayout(context);
                texts.setOrientation(LinearLayout.VERTICAL);
                TextView name = Ui.text(context, row.method.displayName(), 12, Ui.TEXT);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                texts.addView(name);

                String state = row.method.stateText();
                if (row.group == GROUP_AUTO_HOOK) {
                    state = hooked ? "本次已恢复 Hook" : "待恢复（本进程暂未 Hook）";
                }
                TextView hint = Ui.text(context, state, 10, Ui.TEXT_FAINT);
                hint.setPadding(0, Ui.dp(context, 3), 0, 0);
                texts.addView(hint);
                rowView.addView(texts, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                // 没挂上时给一个直接的「Hook」按钮，挂上了才让位给「取消 Hook」。
                if (!hooked) {
                    TextView hookButton = Ui.smallButton(context, "Hook");
                    hookButton.setOnClickListener(view -> hookMethod(row.method));
                    LinearLayout.LayoutParams hookParams = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    hookParams.rightMargin = Ui.dp(context, 6);
                    rowView.addView(hookButton, hookParams);
                }

                TextView action;
                if (row.group == GROUP_AUTO_HOOK) {
                    action = Ui.smallButton(context, hooked ? "取消 Hook" : "移出列表");
                    action.setOnClickListener(view -> {
                        if (hooks.isHooked(row.method.descriptor)) {
                            hooks.unhook(row.method.descriptor);
                        } else {
                            storage.setAutoHook(row.method.descriptor, false);
                        }
                    });
                } else {
                    action = Ui.smallButton(context, "取消收藏");
                    // 只清收藏位：同一个方法可能还被标记了「启动自动 Hook」，
                    // 用 removeStoredMethod 会把那条也一起丢掉。
                    action.setOnClickListener(view ->
                            storage.setMethodFavorite(row.method.descriptor, false));
                }
                rowView.addView(action);
            }
            return rowView;
        }
    }

    private static final class Row {
        final int type;
        final int group;
        final String title;
        final String className;
        final StoredMethod method;

        private Row(int type, int group, String title, String className, StoredMethod method) {
            this.type = type;
            this.group = group;
            this.title = title;
            this.className = className;
            this.method = method;
        }

        static Row header(String title) {
            return new Row(TYPE_HEADER, GROUP_FAVORITE, title, null, null);
        }

        static Row empty(String title) {
            return new Row(TYPE_EMPTY, GROUP_FAVORITE, title, null, null);
        }

        static Row clazz(String className) {
            return new Row(TYPE_CLASS, GROUP_FAVORITE, null, className, null);
        }

        static Row method(int group, StoredMethod method) {
            return new Row(TYPE_METHOD, group, null, null, method);
        }
    }
}
