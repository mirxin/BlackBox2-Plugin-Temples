package com.boxdebug.layout;

import android.content.Context;
import android.content.res.Configuration;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.boxdebug.core.ClassSearch;
import com.boxdebug.core.HookRegistry;
import com.boxdebug.core.MemorySearch;
import com.boxdebug.core.NativeDebug;
import com.boxdebug.core.ProcessPeer;
import com.boxdebug.core.ProcessRegistry;
import com.boxdebug.core.Storage;
import com.boxdebug.core.ValueType;

import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;

import java.util.List;

/**
 * 全屏调试面板：顶部标题栏 + 空间切换 + 四个页面。
 *
 * <p>Java 空间看类、Hook Java 方法；Native 空间看 so 库、Hook 原生函数、搜内存。
 * 两个空间的标签页用同一组下标，只有图标和标题跟着变；设置页两个空间共用。</p>
 */
public final class DebugPanel extends FrameLayout implements Screen, ScreenHost {

    private static final String[] JAVA_TITLES = {"搜索", "收藏", "日志", "设置"};
    private static final String[] NATIVE_TITLES = {"so 库", "Native Hook", "内存", "设置"};

    private static final int[] JAVA_ICONS = {
            NavIconView.ICON_SEARCH,
            NavIconView.ICON_STAR,
            NavIconView.ICON_LOG,
            NavIconView.ICON_SETTINGS
    };
    private static final int[] NATIVE_ICONS = {
            NavIconView.ICON_MODULE,
            NavIconView.ICON_HOOK,
            NavIconView.ICON_MEMORY,
            NavIconView.ICON_SETTINGS
    };

    /** 由 DebugOverlay 注入：真正弹出选择器时复用浮窗上唯一的那个实例。 */
    public interface ProcessPickerDelegate {
        /** @return 已经处理完（弹出成功或不需要选）时为 true */
        boolean showPicker(Runnable onDismiss);
    }

    private final Context context;
    private final Storage storage;
    private final ClassSearch classSearch;
    private final HookRegistry hooks;
    private final NativeDebug nativeDebug;
    private final MemorySearch memorySearch;
    private final ProcessRegistry processes;
    private final Runnable onClose;
    private ProcessPickerDelegate processPickerDelegate;

    private final SearchScreen searchScreen;
    private final FavoritesScreen favoritesScreen;
    private final LogsScreen logsScreen;
    private final ModulesScreen modulesScreen;
    private final NativeHooksScreen nativeHooksScreen;
    private final MemoryScreen memoryScreen;
    private final SettingsScreen settingsScreen;

    private final TextView title;
    private final TextView processBadge;
    private final TextView javaTab;
    private final TextView nativeTab;
    private final LinearLayout body;
    private final LinearLayout navBar;
    private final View navDivider;
    private final FrameLayout content;
    private final NavIconView[] navIcons = new NavIconView[4];
    private final FrameLayout[] navTabs = new FrameLayout[4];

    private Screen currentScreen;
    private int currentTab = -1;
    private int space;
    private Sheet sheet;
    /** 当前是否按横排布局（工具栏在左侧竖着排）。 */
    private boolean landscape;

    public DebugPanel(Context context, Storage storage, ClassSearch classSearch,
                      HookRegistry hooks, NativeDebug nativeDebug, MemorySearch memorySearch,
                      ProcessRegistry processes, Runnable onClose) {
        super(context);
        this.context = context;
        this.storage = storage;
        this.classSearch = classSearch;
        this.hooks = hooks;
        this.nativeDebug = nativeDebug;
        this.memorySearch = memorySearch;
        this.processes = processes;
        this.onClose = onClose;
        this.space = storage.getSpace();

        setBackgroundColor(Ui.BG);
        setClickable(true);
        setFocusable(true);

        LinearLayout main = new LinearLayout(context);
        main.setOrientation(LinearLayout.VERTICAL);
        addView(main, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Ui.BAR);
        topBar.setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 8), 0);

        TextView close = Ui.text(context, "×", 24, Ui.TEXT_DIM);
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, 0, Ui.dp(context, 10), Ui.dp(context, 2));
        close.setClickable(true);
        close.setOnClickListener(view -> {
            if (onClose != null) {
                onClose.run();
            }
        });
        topBar.addView(close);

        title = Ui.text(context, "BoxDebug", 15, Ui.TEXT);
        title.setSingleLine(true);
        topBar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 多进程时显示当前调试的进程，点一下可以重新选。
        processBadge = Ui.text(context, "", 10, Ui.TEXT_DIM);
        processBadge.setGravity(Gravity.CENTER);
        processBadge.setSingleLine(true);
        processBadge.setEllipsize(android.text.TextUtils.TruncateAt.START);
        processBadge.setPadding(Ui.dp(context, 8), Ui.dp(context, 4),
                Ui.dp(context, 8), Ui.dp(context, 4));
        processBadge.setBackground(Ui.background(Ui.SURFACE_2, 0f));
        processBadge.setClickable(true);
        processBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.rightMargin = Ui.dp(context, 6);
        topBar.addView(processBadge, badgeParams);

        javaTab = spaceTab("Java", Storage.SPACE_JAVA);
        topBar.addView(javaTab);
        nativeTab = spaceTab("Native", Storage.SPACE_NATIVE);
        topBar.addView(nativeTab, spaced());

        main.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 46)));

        // 竖排时工具栏在顶部一行；横排时挪到左边一列（见 applyOrientation）。
        body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        main.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        navBar = new LinearLayout(context);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(Ui.BAR);
        navBar.setPadding(0, Ui.dp(context, 2), 0, 0);
        for (int i = 0; i < navIcons.length; i++) {
            final int tab = i;
            FrameLayout tabView = new FrameLayout(context);
            tabView.setClickable(true);
            NavIconView icon = new NavIconView(context, JAVA_ICONS[i]);
            icon.setOnClickListener(view -> showTab(tab));
            tabView.addView(icon, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            tabView.setOnClickListener(view -> showTab(tab));
            navIcons[i] = icon;
            navTabs[i] = tabView;
            navBar.addView(tabView, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        body.addView(navBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 50)));

        navDivider = Ui.divider(context);
        body.addView(navDivider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.7f))));

        content = new FrameLayout(context);
        content.setBackgroundColor(Ui.BG);
        body.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        searchScreen = new SearchScreen(context, storage, classSearch, this);
        favoritesScreen = new FavoritesScreen(context, storage, hooks, classSearch, this);
        logsScreen = new LogsScreen(context, hooks, this);
        modulesScreen = new ModulesScreen(context, nativeDebug, this);
        nativeHooksScreen = new NativeHooksScreen(context, nativeDebug, this);
        memoryScreen = new MemoryScreen(context, memorySearch, storage, this);
        settingsScreen = new SettingsScreen(context, storage, nativeDebug, hooks, processes,
                this);

        applySpaceChrome();
        // 构造时还没有尺寸，先按资源配置定一次；真正量完 onSizeChanged 会再校正。
        applyOrientation(getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE);
        showTab(0);
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyOrientation(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        // 浮窗挂在 Activity 层时不一定收到 onConfigurationChanged，用宽高兜底。
        if (width > 0 && height > 0) {
            applyOrientation(width > height);
        }
    }

    /**
     * 按横竖屏切换工具栏位置：竖屏在顶部一行，横屏挪到左边一列。
     *
     * <p>横屏时竖向只有 ~400dp，标题栏 + 工具栏两行会把内容区挤得很窄，挪到左边能把
     * 高度全留给列表。</p>
     */
    private void applyOrientation(boolean wantLandscape) {
        if (wantLandscape == landscape && navBar.getParent() == body) {
            return;
        }
        landscape = wantLandscape;
        body.removeAllViews();
        body.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        navBar.setOrientation(landscape ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        // 竖屏图标偏上一点更好看；横屏竖排时不需要额外上边距。
        navBar.setPadding(0, landscape ? 0 : Ui.dp(context, 2), 0, 0);
        // 换方向要重新量一遍，先摘干净再按新方向加回去。
        navBar.removeAllViews();
        for (int i = 0; i < navTabs.length; i++) {
            if (landscape) {
                navBar.addView(navTabs[i], new LinearLayout.LayoutParams(
                        Ui.dp(context, 46), 0, 1f));
            } else {
                navBar.addView(navTabs[i], new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }
        }
        if (landscape) {
            body.addView(navBar, new LinearLayout.LayoutParams(
                    Ui.dp(context, 46), ViewGroup.LayoutParams.MATCH_PARENT, 0f));
            navDivider.setLayoutParams(new LinearLayout.LayoutParams(
                    Math.max(1, Ui.dp(context, 0.7f)), ViewGroup.LayoutParams.MATCH_PARENT));
            body.addView(navDivider);
            body.addView(content, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        } else {
            body.addView(navBar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 50)));
            navDivider.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.7f))));
            body.addView(navDivider);
            body.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        int active = currentTab;
        currentTab = -1;
        if (active >= 0) {
            showTab(active);
        }
    }

    private TextView spaceTab(String label, int target) {
        TextView view = Ui.text(context, label, 12, Ui.TEXT_FAINT);
        view.setGravity(Gravity.CENTER);
        view.setPadding(Ui.dp(context, 10), Ui.dp(context, 5),
                Ui.dp(context, 10), Ui.dp(context, 5));
        view.setClickable(true);
        view.setOnClickListener(v -> showSpace(target));
        return view;
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = Ui.dp(context, 4);
        return params;
    }

    private void applySpaceChrome() {
        boolean nativeSpace = space == Storage.SPACE_NATIVE;
        javaTab.setBackground(Ui.background(nativeSpace ? Ui.BAR : Ui.SURFACE_2, 0f));
        javaTab.setTextColor(nativeSpace ? Ui.TEXT_FAINT : Ui.TEXT);
        nativeTab.setBackground(Ui.background(nativeSpace ? Ui.SURFACE_2 : Ui.BAR, 0f));
        nativeTab.setTextColor(nativeSpace ? Ui.TEXT : Ui.TEXT_FAINT);
        int[] icons = nativeSpace ? NATIVE_ICONS : JAVA_ICONS;
        for (int i = 0; i < navIcons.length; i++) {
            navIcons[i].setIcon(icons[i]);
        }
    }

    @Override
    public void showSpace(int newSpace) {
        if (newSpace != Storage.SPACE_JAVA && newSpace != Storage.SPACE_NATIVE) {
            return;
        }
        if (newSpace == space) {
            return;
        }
        space = newSpace;
        storage.setSpace(newSpace);
        applySpaceChrome();
        // 设置页在两个空间里都存在，停留原处比跳回第一个标签更顺手。
        showTab(currentTab == TAB_SETTINGS ? TAB_SETTINGS : 0);
    }

    @Override
    public int getSpace() {
        return space;
    }

    @Override
    public void showTab(int tab) {
        if (tab < 0 || tab >= navIcons.length) {
            return;
        }
        closeSheet();
        if (currentScreen != null) {
            currentScreen.onHidden();
        }
        currentTab = tab;
        for (int i = 0; i < navIcons.length; i++) {
            navIcons[i].setActive(i == tab);
        }
        boolean nativeSpace = space == Storage.SPACE_NATIVE;
        Screen next;
        if (nativeSpace) {
            switch (tab) {
                case TAB_NATIVE_HOOKS:
                    next = nativeHooksScreen;
                    break;
                case TAB_MEMORY:
                    next = memoryScreen;
                    break;
                case TAB_SETTINGS:
                    next = settingsScreen;
                    break;
                case TAB_MODULES:
                default:
                    next = modulesScreen;
                    break;
            }
        } else {
            switch (tab) {
                case TAB_FAVORITES:
                    next = favoritesScreen;
                    break;
                case TAB_LOGS:
                    next = logsScreen;
                    break;
                case TAB_SETTINGS:
                    next = settingsScreen;
                    break;
                case TAB_SEARCH:
                default:
                    next = searchScreen;
                    break;
            }
        }
        content.removeAllViews();
        currentScreen = next;
        content.addView(next.getView(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        String[] titles = nativeSpace ? NATIVE_TITLES : JAVA_TITLES;
        title.setText("BoxDebug / " + (nativeSpace ? "Native" : "Java")
                + " / " + titles[tab]);
        refreshProcessLabel();
        next.onShown();
    }

    @Override
    public void openClassSearch(String className) {
        if (className == null || className.isEmpty()) {
            return;
        }
        if (space != Storage.SPACE_JAVA) {
            showSpace(Storage.SPACE_JAVA);
        }
        showTab(TAB_SEARCH);
        searchScreen.searchFor(className);
    }

    @Override
    public void openMemory(long address, ValueType type) {
        if (space != Storage.SPACE_NATIVE) {
            showSpace(Storage.SPACE_NATIVE);
        }
        showTab(TAB_MEMORY);
        memoryScreen.openMemory(address, type);
    }

    @Override
    public void showMethodDetail(MethodData methodData) {
        if (methodData == null) {
            return;
        }
        showSheet(new DetailSheet(context, storage, hooks, methodData, null,
                methodData.getDeclaredClassName(), this::closeSheet));
    }

    @Override
    public void showFieldDetail(FieldData fieldData) {
        if (fieldData == null) {
            return;
        }
        showSheet(new DetailSheet(context, storage, hooks, null, fieldData,
                fieldData.getDeclaredClassName(), this::closeSheet));
    }

    @Override
    public void showProcessPicker(Runnable onDone) {
        // DebugOverlay 持有唯一的 picker 实例，走它的路径才能避免两个选择器叠在一起
        // （比如 Activity 恢复后重试弹出的那个）。没注入时才退回自己实现。
        ProcessPickerDelegate delegate = this.processPickerDelegate;
        if (delegate != null) {
            delegate.showPicker(onDone);
            return;
        }
        if (processes == null) {
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        List<ProcessPeer> peers = processes.livePeers();
        if (peers.size() < 2) {
            processes.clearChoicePending();
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        showSheet(new ProcessPickerSheet(context, processes, peers, () -> {
            closeSheet();
            refreshProcessLabel();
            if (onDone != null) {
                onDone.run();
            }
        }));
    }

    /** 由 DebugOverlay 注入，让顶栏徽标和设置页的「选择调试进程」都走同一个 picker。 */
    public void setProcessPickerDelegate(ProcessPickerDelegate delegate) {
        this.processPickerDelegate = delegate;
    }

    /** 把「当前调试进程」显示在标题栏，多进程时才能一眼看出自己在调试谁。 */
    private void refreshProcessLabel() {
        if (processes == null) {
            return;
        }
        String processName = processes.processName();
        boolean multiProcess = processes.livePeers().size() > 1;
        processBadge.setText(multiProcess && !processName.isEmpty() ? processShortName() : "");
        processBadge.setVisibility(multiProcess && !processName.isEmpty()
                ? View.VISIBLE : View.GONE);
        processBadge.setOnClickListener(view -> showProcessPicker(null));
    }

    /** 进程名太长时只留冒号后面的部分（com.game:remote → remote）。 */
    private String processShortName() {
        String processName = processes.processName();
        String suffix = processName.startsWith(processes.packageName())
                ? processName.substring(processes.packageName().length()) : processName;
        if (suffix.startsWith(":")) {
            suffix = suffix.substring(1);
        }
        return suffix.isEmpty() ? processName : suffix;
    }

    @Override
    public void showInfo(String titleText, String body) {
        showSheet(new InfoSheet(context, titleText, body, this::closeSheet));
    }

    @Override
    public void showSheet(Sheet sheet) {
        closeSheet();
        this.sheet = sheet;
        addSheet(sheet);
    }

    private void addSheet(Sheet target) {
        addView(target.getView(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        target.getView().bringToFront();
    }

    /** 弹层自己点背景关闭时不会通知面板，这里把已经脱离父容器的引用清掉。 */
    private void pruneSheet() {
        if (sheet != null && sheet.getView().getParent() == null) {
            sheet = null;
        }
    }

    private void closeSheet() {
        if (sheet != null) {
            Sheet current = sheet;
            sheet = null;
            current.close();
        }
    }

    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) context.getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(content.getWindowToken(), 0);
        }
        content.clearFocus();
    }

    @Override
    public View getView() {
        return this;
    }

    @Override
    public void onShown() {
        pruneSheet();
        // 浮窗藏着的时候可能有别的进程启动 / 退出，每次打开都对一下进程徽标。
        refreshProcessLabel();
        if (currentScreen == null) {
            showTab(0);
        } else {
            currentScreen.onShown();
        }
    }

    @Override
    public void onHidden() {
        hideKeyboard();
        closeSheet();
        if (currentScreen != null) {
            currentScreen.onHidden();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // 浮窗获得焦点后音量键 / 返回键不会再进入 Activity；在根布局统一拦截。
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (onClose != null) {
                onClose.run();
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_UP
                && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            return onBack();
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onBack() {
        pruneSheet();
        if (sheet != null) {
            closeSheet();
            return true;
        }
        if (currentScreen != null && currentScreen.onBack()) {
            return true;
        }
        if (currentTab != 0) {
            showTab(0);
            return true;
        }
        if (onClose != null) {
            onClose.run();
            return true;
        }
        return false;
    }
}
