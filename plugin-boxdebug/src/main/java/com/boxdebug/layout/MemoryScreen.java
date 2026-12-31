package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.boxdebug.core.MemorySearch;
import com.boxdebug.core.SavedAddress;
import com.boxdebug.core.Storage;
import com.boxdebug.core.ValueType;
import com.boxdebug.nativebridge.NativeBridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 内存页：搜索 / 筛选 / 查看 / 修改 / 记录地址，以及附近内存的 hex 视图。
 *
 * <p>三种模式共用一个列表：搜索结果、记录的地址、某个地址附近的 hex。搜索本身较慢，
 * 由 {@link MemorySearch} 在后台线程完成，这里只负责把结果铺出来。</p>
 */
public final class MemoryScreen implements Screen {

    private static final int MODE_RESULTS = 0;
    private static final int MODE_SAVED = 1;
    private static final int MODE_HEX = 2;

    private static final int HEX_SIZE = 256;
    private static final int HEX_BACK = 64;

    private final Context context;
    private final MemorySearch memorySearch;
    private final Storage storage;
    private final ScreenHost host;

    private final LinearLayout root;
    private final TextView backButton;
    private final TextView titleView;
    private final TextView typeButton;
    private final TextView savedButton;
    private final LinearLayout inputRow;
    private final EditText input;
    private final TextView status;
    private final ListView list;
    private final ResultAdapter resultAdapter;
    private final SavedAdapter savedAdapter;
    private final HexAdapter hexAdapter;

    // 只关心「记录的地址」变化；关注类变化与本页无关，所以重写 onSavedAddressesChanged。
    private final Storage.Listener storageListener = new Storage.Listener() {
        @Override
        public void onFollowedClassesChanged() {
        }

        @Override
        public void onSavedAddressesChanged() {
            if (mode == MODE_SAVED) {
                refreshSaved();
            }
        }
    };

    private int mode = MODE_RESULTS;
    private ValueType type = ValueType.DWORD;
    private boolean writableOnly = true;
    private long focusAddress;
    private byte[] focusBytes;

    public MemoryScreen(Context context, MemorySearch memorySearch, Storage storage,
                        ScreenHost host) {
        this.context = context;
        this.memorySearch = memorySearch;
        this.storage = storage;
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
        backButton.setOnClickListener(view -> showResults());
        header.addView(backButton);

        titleView = Ui.text(context, "内存", 13, Ui.TEXT);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        savedButton = Ui.smallButton(context, "记录");
        savedButton.setOnClickListener(view -> toggleSaved());
        header.addView(savedButton);

        typeButton = Ui.smallButton(context, type.label);
        LinearLayout.LayoutParams typeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        typeParams.leftMargin = Ui.dp(context, 6);
        typeButton.setOnClickListener(view -> pickType());
        header.addView(typeButton, typeParams);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(context, 42)));

        inputRow = new LinearLayout(context);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(Ui.dp(context, 10), Ui.dp(context, 8),
                Ui.dp(context, 10), Ui.dp(context, 6));

        input = new EditText(context);
        input.setSingleLine(true);
        input.setTextSize(13);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.TEXT_FAINT);
        input.setHint("要搜索的值");
        input.setBackground(Ui.background(Ui.SURFACE, Ui.STROKE, Ui.dp(context, 5)));
        input.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        inputRow.addView(input, new LinearLayout.LayoutParams(0, Ui.dp(context, 42), 1f));

        TextView searchButton = Ui.primaryButton(context, "搜索");
        searchButton.setMinHeight(Ui.dp(context, 42));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(context, 42));
        searchParams.leftMargin = Ui.dp(context, 6);
        searchButton.setOnClickListener(view -> performSearch());
        inputRow.addView(searchButton, searchParams);

        TextView filterButton = Ui.button(context, "筛选");
        filterButton.setMinHeight(Ui.dp(context, 42));
        LinearLayout.LayoutParams filterParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(context, 42));
        filterParams.leftMargin = Ui.dp(context, 6);
        filterButton.setOnClickListener(view -> performFilter());
        inputRow.addView(filterButton, filterParams);
        root.addView(inputRow);

        LinearLayout toolbar = new LinearLayout(context);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), Ui.dp(context, 6));

        TextView resetButton = Ui.smallButton(context, "重置");
        resetButton.setOnClickListener(view -> resetSearch());
        toolbar.addView(resetButton);

        TextView scopeButton = Ui.smallButton(context, "仅可写");
        scopeButton.setOnClickListener(view -> {
            writableOnly = !writableOnly;
            scopeButton.setText(writableOnly ? "仅可写" : "全部内存");
        });
        LinearLayout.LayoutParams scopeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scopeParams.leftMargin = Ui.dp(context, 6);
        toolbar.addView(scopeButton, scopeParams);

        TextView jumpButton = Ui.smallButton(context, "跳转");
        jumpButton.setOnClickListener(view -> jumpToAddress());
        LinearLayout.LayoutParams jumpParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        jumpParams.leftMargin = Ui.dp(context, 6);
        toolbar.addView(jumpButton, jumpParams);
        root.addView(toolbar);

        status = Ui.text(context, "选择类型并输入值开始搜索", 12, Ui.TEXT_DIM);
        status.setPadding(Ui.dp(context, 12), 0, Ui.dp(context, 12), Ui.dp(context, 6));
        root.addView(status);

        list = new ListView(context);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setBackgroundColor(Ui.BG);
        list.setCacheColorHint(Color.TRANSPARENT);
        resultAdapter = new ResultAdapter();
        savedAdapter = new SavedAdapter();
        hexAdapter = new HexAdapter();
        list.setAdapter(resultAdapter);
        list.setOnItemClickListener((parent, view, position, id) -> onRowClick(position));
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        storage.addListener(storageListener);
        updateChrome();
    }

    // ---- 模式与外观 ----

    private void updateChrome() {
        boolean hex = mode == MODE_HEX;
        savedButton.setText(mode == MODE_SAVED ? "结果" : "记录");
        backButton.setVisibility(hex || mode == MODE_SAVED ? View.VISIBLE : View.INVISIBLE);
        inputRow.setVisibility(hex ? View.GONE : View.VISIBLE);
        titleView.setText(hex ? "0x" + Long.toHexString(focusAddress) : "内存");
        list.setAdapter(mode == MODE_SAVED ? savedAdapter
                : (mode == MODE_HEX ? hexAdapter : resultAdapter));
    }

    private void showResults() {
        mode = MODE_RESULTS;
        updateChrome();
        status.setText(resultAdapter.getCount() == 0
                ? "选择类型并输入值开始搜索"
                : "共 " + resultAdapter.getCount() + " 处结果");
    }

    private void resetSearch() {
        memorySearch.reset();
        resultAdapter.setItems(new long[0]);
        mode = MODE_RESULTS;
        updateChrome();
        status.setText("已重置，重新搜索");
    }

    private void toggleSaved() {
        if (mode == MODE_SAVED) {
            showResults();
            return;
        }
        mode = MODE_SAVED;
        updateChrome();
        refreshSaved();
    }

    private void refreshSaved() {
        List<SavedAddress> saved = storage.getSavedAddresses();
        savedAdapter.setItems(saved);
        status.setText(saved.isEmpty() ? "还没有记录的地址" : "记录 " + saved.size() + " 个地址");
    }

    private void pickType() {
        List<ActionSheet.Row> rows = new ArrayList<>();
        rows.add(new ActionSheet.Row("当前类型", type.label + "（" + type.byteSize + " 字节）"));
        rows.add(new ActionSheet.Row("说明", "搜索与显示都按这个宽度解释内存"));
        List<ActionSheet.Action> actions = new ArrayList<>();
        ValueType[] ordered = {ValueType.BYTE, ValueType.WORD, ValueType.DWORD,
                ValueType.QWORD, ValueType.FLOAT, ValueType.DOUBLE, ValueType.UTF8};
        for (ValueType value : ordered) {
            actions.add(new ActionSheet.Action(value.label, value == type, () -> {
                type = value;
                typeButton.setText(type.label);
                input.setHint(type == ValueType.UTF8
                        ? "要搜索的文本" : "要搜索的值（支持 0x 前缀）");
                memorySearch.reset();
                resultAdapter.setItems(new long[0]);
                status.setText("类型切换为 " + type.label + "，重新搜索");
            }));
        }
        host.showSheet(new ActionSheet(context, "值类型", rows, actions, null));
    }

    // ---- 搜索 ----

    private void performSearch() {
        byte[] pattern = type.encode(input.getText().toString());
        if (pattern == null || pattern.length == 0) {
            status.setText("输入无效");
            return;
        }
        hideKeyboard();
        status.setText("搜索中…");
        memorySearch.search(type, pattern, 0, writableOnly, (addresses, message) -> {
            mode = MODE_RESULTS;
            updateChrome();
            resultAdapter.setItems(addresses);
            status.setText(message);
        });
    }

    private void performFilter() {
        byte[] pattern = type.encode(input.getText().toString());
        if (pattern == null || pattern.length == 0) {
            status.setText("输入无效");
            return;
        }
        hideKeyboard();
        status.setText("筛选中…");
        memorySearch.filter(pattern, 0, (addresses, message) -> {
            resultAdapter.setItems(addresses);
            status.setText(message);
        });
    }

    private void jumpToAddress() {
        InputSheet sheet = new InputSheet(context, "跳转到地址", "0x1234abcd", "", text -> {
            long address;
            try {
                String value = text.trim();
                if (value.startsWith("0x") || value.startsWith("0X")) {
                    address = Long.parseUnsignedLong(value.substring(2), 16);
                } else {
                    address = Long.parseLong(value);
                }
            } catch (NumberFormatException error) {
                status.setText("地址格式不对");
                return;
            }
            openMemory(address, type);
        }, null);
        host.showSheet(sheet);
    }

    // ---- 附近内存 ----

    /** 切到 hex 视图，显示 address 附近的内存。 */
    public void openMemory(long address, ValueType type) {
        if (type != null) {
            this.type = type;
            typeButton.setText(type.label);
        }
        long start = address - HEX_BACK;
        if (start < 0) {
            start = 0;
        }
        start = start & ~0xFL;
        focusAddress = address;
        focusBytes = NativeBridge.read(start, HEX_SIZE);
        hexAdapter.setItems(start, focusBytes, address);
        mode = MODE_HEX;
        updateChrome();
        status.setText(focusBytes == null || focusBytes.length == 0
                ? "读不到 0x" + Long.toHexString(start) + " 附近的内存"
                : "附近 " + HEX_SIZE + " 字节，点任意一行查看该地址");
    }

    private void onRowClick(int position) {
        if (mode == MODE_RESULTS) {
            long address = resultAdapter.getItem(position);
            showAddressDetail(address);
        } else if (mode == MODE_SAVED) {
            SavedAddress saved = savedAdapter.getItem(position);
            if (saved != null) {
                showSavedDetail(saved);
            }
        } else {
            long address = hexAdapter.addressAt(position);
            if (address != 0) {
                showAddressDetail(address);
            }
        }
    }

    private void showAddressDetail(long address) {
        byte[] bytes = NativeBridge.read(address, 16);
        List<ActionSheet.Row> rows = new ArrayList<>();
        rows.add(new ActionSheet.Row("地址", ActionSheet.hex(address)));
        rows.add(new ActionSheet.Row("权限", permText(NativeBridge.protection(address))));
        for (ValueType value : new ValueType[]{ValueType.BYTE, ValueType.WORD,
                ValueType.DWORD, ValueType.QWORD, ValueType.FLOAT, ValueType.DOUBLE}) {
            rows.add(new ActionSheet.Row(value.label, value.decode(bytes, 0)));
        }
        rows.add(new ActionSheet.Row("原始字节", rawHex(bytes, 16)));
        boolean saved = storage.isSaved(address);

        List<ActionSheet.Action> actions = new ArrayList<>();
        actions.add(new ActionSheet.Action("写值", true, () -> writeValue(address, type)));
        actions.add(new ActionSheet.Action(saved ? "取消记录" : "记录", false, () -> {
            if (storage.isSaved(address)) {
                storage.removeAddress(address);
            } else {
                storage.saveAddress(address, type, "");
            }
            if (mode == MODE_SAVED) {
                refreshSaved();
            }
        }));
        actions.add(new ActionSheet.Action("附近", false, () -> openMemory(address, type)));
        host.showSheet(new ActionSheet(context, "内存地址", rows, actions, null));
    }

    private void showSavedDetail(SavedAddress saved) {
        byte[] bytes = NativeBridge.read(saved.address, 16);
        List<ActionSheet.Row> rows = new ArrayList<>();
        rows.add(new ActionSheet.Row("地址", saved.addressText()));
        rows.add(new ActionSheet.Row("备注", saved.note == null || saved.note.isEmpty()
                ? "（无）" : saved.note));
        rows.add(new ActionSheet.Row("类型", saved.type().label));
        rows.add(new ActionSheet.Row("当前值", saved.type().decode(bytes, 0)));
        rows.add(new ActionSheet.Row("权限", permText(NativeBridge.protection(saved.address))));

        List<ActionSheet.Action> actions = new ArrayList<>();
        actions.add(new ActionSheet.Action("写值", true, () ->
                writeValue(saved.address, saved.type())));
        actions.add(new ActionSheet.Action("备注", false, () -> {
            InputSheet sheet = new InputSheet(context, "备注", "例如 金币", saved.note, text -> {
                storage.renameAddress(saved.address, text);
                refreshSaved();
            }, null);
            host.showSheet(sheet);
        }));
        actions.add(new ActionSheet.Action("附近", false, () ->
                openMemory(saved.address, saved.type())));
        host.showSheet(new ActionSheet(context, saved.title(), rows, actions, null));
    }

    private void writeValue(long address, ValueType valueType) {
        byte[] current = NativeBridge.read(address, valueType.byteSize);
        String initial = current == null ? "" : valueType.decode(current, 0);
        InputSheet sheet = new InputSheet(context, "写值到 " + ActionSheet.hex(address),
                valueType.label + "（" + valueType.byteSize + " 字节）", initial, text -> {
            byte[] data = valueType.encode(text);
            if (data == null || data.length == 0) {
                status.setText("输入无效");
                return;
            }
            boolean ok = NativeBridge.write(address, data);
            status.setText(ok ? "已写入 " + text.trim() + " → " + ActionSheet.hex(address)
                    : "写入失败（该地址不可写？）");
            if (mode == MODE_RESULTS) {
                resultAdapter.notifyDataSetChanged();
            } else if (mode == MODE_HEX) {
                long start = hexAdapter.startAddress();
                focusBytes = NativeBridge.read(start, HEX_SIZE);
                hexAdapter.setItems(start, focusBytes, focusAddress);
            } else {
                refreshSaved();
            }
        }, null);
        host.showSheet(sheet);
    }

    // ---- 工具 ----

    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) context.getSystemService(
                Context.INPUT_METHOD_SERVICE);
        if (manager != null) {
            manager.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        input.clearFocus();
    }

    private static String permText(int prot) {
        if (prot < 0) {
            return "未映射";
        }
        StringBuilder builder = new StringBuilder();
        builder.append((prot & 4) != 0 ? 'r' : '-');
        builder.append((prot & 2) != 0 ? 'w' : '-');
        builder.append((prot & 1) != 0 ? 'x' : '-');
        return builder.toString();
    }

    private static String rawHex(byte[] bytes, int count) {
        if (bytes == null || bytes.length == 0) {
            return "读取失败";
        }
        StringBuilder builder = new StringBuilder();
        int limit = Math.min(count, bytes.length);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                builder.append(' ');
            }
            builder.append(String.format(Locale.US, "%02x", bytes[i] & 0xFF));
        }
        return builder.toString();
    }

    @Override
    public View getView() {
        return root;
    }

    @Override
    public void onShown() {
        if (mode == MODE_SAVED) {
            refreshSaved();
        } else if (mode == MODE_RESULTS) {
            resultAdapter.setItems(memorySearch.getResults());
        }
    }

    @Override
    public void onHidden() {
        hideKeyboard();
    }

    @Override
    public boolean onBack() {
        if (mode != MODE_RESULTS) {
            showResults();
            return true;
        }
        return false;
    }

    // ---- 适配器 ----

    private final class ResultAdapter extends BaseAdapter {

        private long[] items = new long[0];

        void setItems(long[] addresses) {
            items = addresses == null ? new long[0] : addresses;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.length;
        }

        @Override
        public Long getItem(int position) {
            return items[position];
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            long address = items[position];
            holder.title.setText(ActionSheet.hex(address));
            byte[] bytes = NativeBridge.read(address, 16);
            holder.subtitle.setText(type.decode(bytes, 0)
                    + (storage.isSaved(address) ? "   ★" : ""));
            holder.badge.setVisibility(View.GONE);
            return holder.row;
        }
    }

    private final class SavedAdapter extends BaseAdapter {

        private final List<SavedAddress> items = new ArrayList<>();

        void setItems(List<SavedAddress> saved) {
            items.clear();
            if (saved != null) {
                items.addAll(saved);
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public SavedAddress getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            SavedAddress saved = items.get(position);
            holder.title.setText(saved.title());
            byte[] bytes = NativeBridge.read(saved.address, 16);
            holder.subtitle.setText(saved.addressText() + "   "
                    + saved.type().decode(bytes, 0));
            holder.badge.setVisibility(View.GONE);
            return holder.row;
        }
    }

    private final class HexAdapter extends BaseAdapter {

        private long start;
        private byte[] bytes = new byte[0];
        private long highlight;

        void setItems(long start, byte[] bytes, long highlight) {
            this.start = start;
            this.bytes = bytes == null ? new byte[0] : bytes;
            this.highlight = highlight;
            notifyDataSetChanged();
        }

        long startAddress() {
            return start;
        }

        /** 第 position 行对应的首地址；越界返回 0。 */
        long addressAt(int position) {
            long address = start + (long) position * 16;
            if (position < 0 || address + 16 > start + bytes.length) {
                return 0;
            }
            return address;
        }

        @Override
        public int getCount() {
            return bytes.length == 0 ? 0 : (bytes.length + 15) / 16;
        }

        @Override
        public Object getItem(int position) {
            return addressAt(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder = RowHolder.obtain(context, convertView);
            long address = addressAt(position);
            int offset = position * 16;
            StringBuilder hex = new StringBuilder();
            StringBuilder ascii = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                int index = offset + i;
                if (index < bytes.length) {
                    int value = bytes[index] & 0xFF;
                    hex.append(String.format(Locale.US, "%02x ", value));
                    ascii.append(value >= 0x20 && value < 0x7F ? (char) value : '.');
                } else {
                    hex.append("   ");
                    ascii.append(' ');
                }
                if (i == 7) {
                    hex.append(' ');
                }
            }
            holder.title.setText(String.format(Locale.US, "%016x", address));
            holder.subtitle.setText(hex + " " + ascii);
            boolean focused = highlight >= address && highlight < address + 16;
            holder.title.setTextColor(focused ? Ui.TEXT : Ui.TEXT_DIM);
            holder.row.setBackground(Ui.background(focused ? Ui.SURFACE_2 : Ui.SURFACE, 0f));
            holder.badge.setVisibility(View.GONE);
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
                holder.row.setBackground(Ui.background(Ui.SURFACE, 0f));
                holder.title.setTextColor(Ui.TEXT);
                return holder;
            }
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(context, 10), Ui.dp(context, 9),
                    Ui.dp(context, 10), Ui.dp(context, 9));

            TextView badge = Ui.text(context, "", 11, Ui.TEXT);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(Ui.background(Ui.SURFACE_2, 0f));
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                    Ui.dp(context, 24), Ui.dp(context, 24));
            badgeParams.rightMargin = Ui.dp(context, 8);
            row.addView(badge, badgeParams);

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = Ui.mono(context, "", 12, Ui.TEXT);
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

            RowHolder holder = new RowHolder(row, badge, title, subtitle);
            row.setTag(holder);
            return holder;
        }
    }
}
