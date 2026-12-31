package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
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

import com.boxdebug.core.ClassSearch;
import com.boxdebug.core.Storage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 搜索页：按 PackageName.ClassName 精确查类，列出方法和字段；可切到方法过滤模式。 */
public final class SearchScreen implements Screen {

    private final Context context;
    private final Storage storage;
    private final ClassSearch classSearch;
    private final ScreenHost host;

    private final LinearLayout root;
    private final EditText input;
    private final TextView followButton;
    private final TextView modeButton;
    private final TextView status;
    private final MemberAdapter adapter;

    private ClassSearch.Result current;
    /** false = 类搜索（输入完整类名）；true = 在已加载的类里按方法名过滤。 */
    private boolean methodMode;

    private final Storage.Listener storageListener = new Storage.Listener() {
        @Override
        public void onFollowedClassesChanged() {
            refreshFollow();
        }

        @Override
        public void onStoredMethodsChanged() {
            // 方法收藏状态会显示在副标题上，刷新一下列表。
            adapter.notifyDataSetChanged();
        }
    };

    public SearchScreen(Context context, Storage storage, ClassSearch classSearch,
                        ScreenHost host) {
        this.context = context;
        this.storage = storage;
        this.classSearch = classSearch;
        this.host = host;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(context, 12), Ui.dp(context, 12),
                Ui.dp(context, 12), Ui.dp(context, 6));
        root.setBackgroundColor(Ui.BG);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        input = new EditText(context);
        input.setSingleLine(true);
        input.setTextSize(14);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.TEXT_FAINT);
        input.setHint("PackageName.ClassName");
        input.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, Ui.dp(context, 5)));
        input.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setMinHeight(Ui.dp(context, 44));
        row.addView(input, new LinearLayout.LayoutParams(0, Ui.dp(context, 44), 1f));

        TextView searchButton = Ui.primaryButton(context, "搜索");
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(context, 44));
        searchParams.leftMargin = Ui.dp(context, 8);
        searchButton.setMinHeight(Ui.dp(context, 44));
        row.addView(searchButton, searchParams);

        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 第二行：左「关注」，右「→ 方法搜索」。四个控件挤一行在竖屏会被压成细条。
        LinearLayout actionRow = new LinearLayout(context);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);

        followButton = Ui.button(context, "关注");
        followButton.setMinHeight(Ui.dp(context, 38));
        actionRow.addView(followButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(context, 38)));

        // 中间弹簧，把模式切换推到右侧。
        actionRow.addView(new View(context), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // 右侧：类搜索 / 方法搜索 切换。方法模式在当前类里按方法名过滤。
        modeButton = Ui.button(context, "→ 方法搜索");
        modeButton.setMinHeight(Ui.dp(context, 38));
        LinearLayout.LayoutParams modeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(context, 38));
        modeParams.leftMargin = Ui.dp(context, 8);
        actionRow.addView(modeButton, modeParams);

        LinearLayout.LayoutParams actionRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionRowParams.topMargin = Ui.dp(context, 8);
        root.addView(actionRow, actionRowParams);

        View divider = Ui.divider(context);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.7f)));
        dividerParams.topMargin = Ui.dp(context, 10);
        root.addView(divider, dividerParams);

        status = Ui.text(context, "输入 PackageName.ClassName", 12, Ui.TEXT_DIM);
        status.setPadding(0, Ui.dp(context, 9), 0, Ui.dp(context, 7));
        root.addView(status);

        ListView list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setBackgroundColor(Ui.BG);
        list.setCacheColorHint(Color.TRANSPARENT);
        adapter = new MemberAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            ClassSearch.Member member = adapter.getItem(position);
            if (member == null) {
                return;
            }
            if (member.method) {
                host.showMethodDetail(member.methodData);
            } else {
                host.showFieldDetail(member.fieldData);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        searchButton.setOnClickListener(view -> {
            if (methodMode && current != null) {
                filterMethods(input.getText().toString());
            } else {
                performSearch(input.getText().toString());
            }
        });
        input.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                if (methodMode && current != null) {
                    filterMethods(input.getText().toString());
                } else {
                    performSearch(input.getText().toString());
                }
                return true;
            }
            return false;
        });
        modeButton.setOnClickListener(view -> setMethodMode(!methodMode));
        followButton.setOnClickListener(view -> {
            if (current == null) {
                return;
            }
            storage.toggleFollowed(current.fullName);
            refreshFollow();
        });

        storage.addListener(storageListener);
        refreshFollow();
    }

    public void searchFor(String fullName) {
        // 从收藏页跳过来一定是要看类，先把模式切回类搜索。
        if (methodMode) {
            methodMode = false;
            applyModeChrome();
        }
        input.setText(fullName);
        input.setSelection(input.getText().length());
        performSearch(fullName);
    }

    /** 类搜索 / 方法过滤 两种模式切换。 */
    private void setMethodMode(boolean enabled) {
        if (methodMode == enabled) {
            return;
        }
        methodMode = enabled;
        applyModeChrome();
        if (enabled) {
            if (current == null) {
                adapter.setItems(new ArrayList<>());
                status.setText("已切到方法搜索：先搜一个类，再按方法名过滤");
            } else {
                input.setText("");
                filterMethods("");
            }
        } else if (current != null) {
            adapter.setItems(current.members);
            status.setText(statusText(current.methodCount + " 个方法"));
        } else {
            status.setText("输入 PackageName.ClassName");
        }
    }

    private void applyModeChrome() {
        // 按钮文字写「点了会切到哪」，比只写当前模式更不容易点错。
        modeButton.setText(methodMode ? "→ 类搜索" : "→ 方法搜索");
        input.setHint(methodMode ? "方法名关键字（在当前类里过滤）" : "PackageName.ClassName");
    }

    /** 在当前类里按方法名 / 签名过滤方法，不重新查 dex。 */
    private void filterMethods(String keyword) {
        hideKeyboard();
        if (current == null) {
            status.setText("先搜索一个类，再按方法名过滤");
            adapter.setItems(new ArrayList<>());
            return;
        }
        String needle = keyword == null ? "" : keyword.trim().toLowerCase(Locale.US);
        List<ClassSearch.Member> matched = new ArrayList<>();
        for (ClassSearch.Member member : current.members) {
            if (!member.method) {
                continue;
            }
            if (needle.isEmpty()
                    || member.title.toLowerCase(Locale.US).contains(needle)
                    || member.fullSignature.toLowerCase(Locale.US).contains(needle)) {
                matched.add(member);
            }
        }
        adapter.setItems(matched);
        status.setText(statusText(needle.isEmpty()
                ? current.methodCount + " 个方法"
                : "匹配 " + matched.size() + " / " + current.methodCount + " 个方法"));
    }

    private String statusText(String suffix) {
        return (current == null ? "" : current.fullName + "   ") + suffix;
    }

    private void performSearch(String raw) {
        hideKeyboard();
        current = null;
        adapter.setItems(new ArrayList<>());
        followButton.setEnabled(false);
        followButton.setAlpha(0.45f);
        status.setText("搜索中…");

        classSearch.search(raw, (result, error) -> {
            if (result == null) {
                current = null;
                adapter.setItems(new ArrayList<>());
                followButton.setEnabled(false);
                followButton.setAlpha(0.45f);
                status.setText(error == null ? "没有找到" : error);
                return;
            }
            current = result;
            status.setText(result.fullName + "   方法 " + result.methodCount
                    + " / 字段 " + result.fieldCount);
            followButton.setEnabled(true);
            followButton.setAlpha(1f);
            refreshFollow();
            if (methodMode) {
                // 方法模式下先清空关键字，把该类的方法全列出来。
                input.setText("");
                filterMethods("");
            } else {
                adapter.setItems(result.members);
            }
        });
    }

    private void refreshFollow() {
        if (current == null) {
            followButton.setText("关注");
            followButton.setEnabled(false);
            followButton.setAlpha(0.45f);
            return;
        }
        followButton.setEnabled(true);
        followButton.setAlpha(1f);
        followButton.setText(storage.isFollowed(current.fullName) ? "取消关注" : "关注");
    }

    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) context.getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        input.clearFocus();
    }

    @Override
    public View getView() {
        return root;
    }

    @Override
    public void onShown() {
        refreshFollow();
        applyModeChrome();
    }

    private final class MemberAdapter extends BaseAdapter {

        private final List<ClassSearch.Member> items = new ArrayList<>();

        void setItems(List<ClassSearch.Member> members) {
            items.clear();
            if (members != null) {
                items.addAll(members);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public ClassSearch.Member getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder holder;
            if (convertView == null) {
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
                title.setEllipsize(TextUtils.TruncateAt.END);
                TextView subtitle = Ui.text(context, "", 11, Ui.TEXT_DIM);
                subtitle.setSingleLine(true);
                subtitle.setEllipsize(TextUtils.TruncateAt.END);
                subtitle.setPadding(0, Ui.dp(context, 3), 0, 0);
                texts.addView(title);
                texts.addView(subtitle);
                row.addView(texts, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView chevron = Ui.text(context, "›", 18, Ui.TEXT_FAINT);
                chevron.setPadding(Ui.dp(context, 8), 0, 0, 0);
                row.addView(chevron);

                holder = new Holder(badge, title, subtitle);
                row.setTag(holder);
                convertView = row;
            } else {
                holder = (Holder) convertView.getTag();
            }

            ClassSearch.Member member = getItem(position);
            holder.badge.setText(member.method ? "M" : "F");
            holder.title.setText(member.title);
            holder.subtitle.setText(decorate(member));
            return convertView;
        }

        /** 副标题后面带上持久化状态，不用点进详情就能看出哪些方法已经收藏 / 会自动恢复。 */
        private String decorate(ClassSearch.Member member) {
            if (member == null) {
                return "";
            }
            if (!member.method) {
                return member.subtitle;
            }
            String descriptor = member.methodData.getDescriptor();
            StringBuilder suffix = new StringBuilder();
            if (storage.isAutoHook(descriptor)) {
                suffix.append(" · 自动恢复");
            } else if (storage.isMethodFavorite(descriptor)) {
                suffix.append(" · 已收藏");
            }
            return suffix.length() == 0 ? member.subtitle : member.subtitle + suffix;
        }
    }

    private static final class Holder {
        final TextView badge;
        final TextView title;
        final TextView subtitle;

        Holder(TextView badge, TextView title, TextView subtitle) {
            this.badge = badge;
            this.title = title;
            this.subtitle = subtitle;
        }
    }
}
