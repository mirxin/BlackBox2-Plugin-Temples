package com.boxdebug.core;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 跨启动保留的轻量状态：关注的类、收藏 / 自动 Hook 的方法、记录下来的内存地址、默认的空间。
 *
 * <p>文件落在 {@code getPluginDataDir()}（{@code <virtual>/cache/plugin-data/boxdebug/}），
 * 而不是 {@code getPluginDir()}——后者在插件升级时会被整个删掉，收藏就丢了。</p>
 *
 * <p>Hook 本身仍然只在当前进程有效，但「哪些方法应该被 Hook」会写进磁盘，等下次启动、
 * 该进程被选为调试目标时由 {@link HookRegistry#restoreStoredHooks} 重新挂上。</p>
 */
public final class Storage {

    private static final String TAG = "BoxDebugStorage";
    private static final String FILE_NAME = "boxdebug-state.json";
    private static final String KEY_FOLLOWED = "followedClasses";
    private static final String KEY_SAVED = "savedAddresses";
    private static final String KEY_SPACE = "space";
    private static final String KEY_METHODS = "methods";

    /** 访客是 Java 应用还是纯 native 进程。纯 native 进程没有 Java space。 */
    public static final int SPACE_JAVA = 0;
    public static final int SPACE_NATIVE = 1;

    public interface Listener {
        void onFollowedClassesChanged();

        default void onSavedAddressesChanged() {
        }

        /** 收藏 / 自动 Hook 的方法集合变化。 */
        default void onStoredMethodsChanged() {
        }
    }

    private final File file;
    private final Set<String> followedClasses = new LinkedHashSet<>();
    private final Map<String, StoredMethod> methods = new LinkedHashMap<>();
    private final List<SavedAddress> savedAddresses = new ArrayList<>();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private int space = SPACE_JAVA;
    /** 上次读到 / 写出的内容指纹，用来判断别的进程有没有改过这个文件。 */
    private String signature = "";
    /** 上次读到 / 写出时文件的修改时间。 */
    private long lastModified;

    public Storage(File dataDir) {
        this.file = new File(dataDir, FILE_NAME);
        load();
    }

    /**
     * 别的进程（或本进程的另一份实例）改过状态文件时重新读一遍。
     *
     * <p>访客应用的几个进程各有一份 {@code Storage}，调试目标会在这几个进程之间切换。如果只靠
     * 启动时读的那份快照，切换过去的进程看到的是过期数据，接着一次保存就会把别人刚写的收藏 /
     * 自动 Hook 记录覆盖掉。所以每次成为调试目标前都先对一下指纹。</p>
     *
     * @return 内容确实变了并已经重新加载时为 true
     */
    public boolean reloadIfModified() {
        long modified = file.lastModified();
        if (modified == 0L) {
            return false;
        }
        synchronized (this) {
            if (modified == lastModified) {
                return false;
            }
        }
        String before;
        synchronized (this) {
            before = signature;
        }
        load();
        String after;
        synchronized (this) {
            after = signature;
        }
        if (before.equals(after)) {
            return false;
        }
        notifyChanged();
        notifyMethods();
        notifySaved();
        return true;
    }

    public File dir() {
        File parent = file.getParentFile();
        return parent == null ? file : parent;
    }

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized boolean isFollowed(String className) {
        return className != null && followedClasses.contains(className);
    }

    public synchronized List<String> getFollowedClasses() {
        return new ArrayList<>(followedClasses);
    }

    public boolean toggleFollowed(String className) {
        boolean followed;
        synchronized (this) {
            if (className == null || className.isEmpty()) {
                return false;
            }
            if (followedClasses.contains(className)) {
                followedClasses.remove(className);
                followed = false;
            } else {
                followedClasses.add(className);
                followed = true;
            }
            saveLocked();
        }
        notifyChanged();
        return followed;
    }

    public void setFollowed(String className, boolean followed) {
        boolean changed = false;
        synchronized (this) {
            if (className == null || className.isEmpty()) {
                return;
            }
            if (followed) {
                changed = followedClasses.add(className);
            } else {
                changed = followedClasses.remove(className);
            }
            if (changed) {
                saveLocked();
            }
        }
        if (changed) {
            notifyChanged();
        }
    }

    public synchronized int getSpace() {
        return space;
    }

    public void setSpace(int space) {
        boolean changed;
        synchronized (this) {
            if (space != SPACE_JAVA && space != SPACE_NATIVE) {
                return;
            }
            changed = this.space != space;
            this.space = space;
            if (changed) {
                saveLocked();
            }
        }
        if (changed) {
            notifyChanged();
        }
    }

    // ---- 收藏 / 自动 Hook 的方法 -------------------------------------------------

    /** 全部持久化的方法，收藏的和要自动 Hook 的都算。 */
    public synchronized List<StoredMethod> getStoredMethods() {
        return Collections.unmodifiableList(new ArrayList<>(methods.values()));
    }

    public synchronized List<StoredMethod> getFavoriteMethods() {
        List<StoredMethod> result = new ArrayList<>();
        for (StoredMethod method : methods.values()) {
            if (method.favorite) {
                result.add(method);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** 需要在启动时恢复 Hook 的方法。 */
    public synchronized List<StoredMethod> getAutoHookMethods() {
        List<StoredMethod> result = new ArrayList<>();
        for (StoredMethod method : methods.values()) {
            if (method.autoHook) {
                result.add(method);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized StoredMethod getStoredMethod(String descriptor) {
        return descriptor == null ? null : methods.get(descriptor);
    }

    public synchronized boolean isMethodFavorite(String descriptor) {
        StoredMethod method = descriptor == null ? null : methods.get(descriptor);
        return method != null && method.favorite;
    }

    public synchronized boolean isAutoHook(String descriptor) {
        StoredMethod method = descriptor == null ? null : methods.get(descriptor);
        return method != null && method.autoHook;
    }

    /** 收藏 / 取消收藏一个方法。返回收藏后的状态。 */
    public boolean toggleMethodFavorite(MethodData methodData) {
        boolean favorite;
        synchronized (this) {
            StoredMethod stored = obtainLocked(methodData);
            if (stored == null) {
                return false;
            }
            stored.favorite = !stored.favorite;
            favorite = stored.favorite;
            dropIfEmptyLocked(stored);
            saveLocked();
        }
        notifyMethods();
        return favorite;
    }

    public void setMethodFavorite(MethodData methodData, boolean favorite) {
        modified(methodData, favorite, null);
    }

    /**
     * 按描述符收藏 / 取消收藏。
     *
     * <p>只清收藏位，不碰「自动 Hook」——一个方法可以既被收藏又要自动 Hook，取消收藏
     * 不该把自动 Hook 一起丢掉。</p>
     */
    public void setMethodFavorite(String descriptor, boolean favorite) {
        boolean changed = false;
        synchronized (this) {
            StoredMethod stored = descriptor == null ? null : methods.get(descriptor);
            if (stored == null || stored.favorite == favorite) {
                return;
            }
            stored.favorite = favorite;
            changed = true;
            dropIfEmptyLocked(stored);
            saveLocked();
        }
        if (changed) {
            notifyMethods();
        }
    }

    /** 标记 / 取消「启动时自动 Hook 这个方法」。 */
    public void setAutoHook(MethodData methodData, boolean autoHook) {
        modified(methodData, null, autoHook);
    }

    /**
     * 按描述符标记 / 取消自动 Hook。
     *
     * <p>取消 Hook 的时候手上只有描述符（{@code HookRecord.key}），没法再构造
     * {@link MethodData}，所以留一个按描述符改的入口。</p>
     */
    public void setAutoHook(String descriptor, boolean autoHook) {
        boolean changed = false;
        synchronized (this) {
            StoredMethod stored = descriptor == null ? null : methods.get(descriptor);
            if (stored == null || stored.autoHook == autoHook) {
                return;
            }
            stored.autoHook = autoHook;
            changed = true;
            dropIfEmptyLocked(stored);
            saveLocked();
        }
        if (changed) {
            notifyMethods();
        }
    }

    private void modified(MethodData methodData, Boolean favorite, Boolean autoHook) {
        boolean changed = false;
        synchronized (this) {
            StoredMethod stored = obtainLocked(methodData);
            if (stored == null) {
                return;
            }
            if (favorite != null && stored.favorite != favorite) {
                stored.favorite = favorite;
                changed = true;
            }
            if (autoHook != null && stored.autoHook != autoHook) {
                stored.autoHook = autoHook;
                changed = true;
            }
            if (changed) {
                dropIfEmptyLocked(stored);
                saveLocked();
            }
        }
        if (changed) {
            notifyMethods();
        }
    }

    /** 彻底忘掉一个方法（收藏和自动 Hook 都清掉）。 */
    public void removeStoredMethod(String descriptor) {
        boolean changed;
        synchronized (this) {
            changed = descriptor != null && methods.remove(descriptor) != null;
            if (changed) {
                saveLocked();
            }
        }
        if (changed) {
            notifyMethods();
        }
    }

    private StoredMethod obtainLocked(MethodData methodData) {
        if (methodData == null || methodData.isStaticInitializer()) {
            return null;
        }
        String descriptor = methodData.getDescriptor();
        StoredMethod stored = methods.get(descriptor);
        if (stored == null) {
            stored = StoredMethod.from(methodData);
            if (stored == null) {
                return null;
            }
            methods.put(descriptor, stored);
        }
        return stored;
    }

    private void dropIfEmptyLocked(StoredMethod stored) {
        if (!stored.visible()) {
            methods.remove(stored.descriptor);
        }
    }

    // ---- 记录的地址 ---------------------------------------------------------------

    public synchronized List<SavedAddress> getSavedAddresses() {
        return Collections.unmodifiableList(new ArrayList<>(savedAddresses));
    }

    public synchronized boolean isSaved(long address) {
        for (SavedAddress saved : savedAddresses) {
            if (saved.address == address) {
                return true;
            }
        }
        return false;
    }

    /** 记录地址。已存在时只更新类型与备注。 */
    public void saveAddress(long address, ValueType type, String note) {
        if (address == 0) {
            return;
        }
        boolean changed = false;
        synchronized (this) {
            for (SavedAddress saved : savedAddresses) {
                if (saved.address == address) {
                    saved.typeCode = type.code;
                    if (note != null) {
                        saved.note = note;
                    }
                    saveLocked();
                    changed = true;
                    break;
                }
            }
            if (!changed) {
                savedAddresses.add(0, new SavedAddress(address, type, note));
                saveLocked();
                changed = true;
            }
        }
        if (changed) {
            notifySaved();
        }
    }

    public void removeAddress(long address) {
        boolean changed = false;
        synchronized (this) {
            // minSdk 23 没有 core library desugaring，不能用 List.removeIf（那是 API 24 起
            // 才有的库方法），手动遍历。
            for (int i = savedAddresses.size() - 1; i >= 0; i--) {
                if (savedAddresses.get(i).address == address) {
                    savedAddresses.remove(i);
                    changed = true;
                }
            }
            if (changed) {
                saveLocked();
            }
        }
        if (changed) {
            notifySaved();
        }
    }

    public void renameAddress(long address, String note) {
        boolean changed = false;
        synchronized (this) {
            for (SavedAddress saved : savedAddresses) {
                if (saved.address == address) {
                    saved.note = note == null ? "" : note;
                    changed = true;
                    break;
                }
            }
            if (changed) {
                saveLocked();
            }
        }
        if (changed) {
            notifySaved();
        }
    }

    private void notifyChanged() {
        for (Listener listener : listeners) {
            try {
                listener.onFollowedClassesChanged();
            } catch (Throwable error) {
                Log.w(TAG, "follow listener failed", error);
            }
        }
    }

    private void notifySaved() {
        for (Listener listener : listeners) {
            try {
                listener.onSavedAddressesChanged();
            } catch (Throwable error) {
                Log.w(TAG, "saved listener failed", error);
            }
        }
    }

    private void notifyMethods() {
        for (Listener listener : listeners) {
            try {
                listener.onStoredMethodsChanged();
            } catch (Throwable error) {
                Log.w(TAG, "method listener failed", error);
            }
        }
    }

    private void load() {
        // 先记 mtime 再读：万一读的过程中别的进程又写了一次，记下的时间比实际内容旧，
        // 下次 reloadIfModified() 会多读一遍 —— 宁可多读一次，也不能把别人的改动当成自己的。
        long modified = file.lastModified();
        JSONObject root = JsonFile.read(file);
        synchronized (this) {
            // 指纹 + mtime 一起记，reloadIfModified() 靠它们判断要不要重新读。
            lastModified = modified;
            signature = root == null ? "" : root.toString();
        }
        if (root == null) {
            return;
        }
        synchronized (this) {
            JSONArray array = root.optJSONArray(KEY_FOLLOWED);
            followedClasses.clear();
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    String value = array.optString(i, "");
                    if (!value.isEmpty()) {
                        followedClasses.add(value);
                    }
                }
            }

            methods.clear();
            JSONArray storedMethods = root.optJSONArray(KEY_METHODS);
            if (storedMethods != null) {
                for (int i = 0; i < storedMethods.length(); i++) {
                    StoredMethod method = StoredMethod.fromJson(
                            storedMethods.optJSONObject(i));
                    if (method != null && method.visible()) {
                        methods.put(method.descriptor, method);
                    }
                }
            }

            savedAddresses.clear();
            JSONArray saved = root.optJSONArray(KEY_SAVED);
            if (saved != null) {
                for (int i = 0; i < saved.length(); i++) {
                    JSONObject item = saved.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    SavedAddress address = new SavedAddress();
                    address.address = item.optLong("address", 0);
                    address.typeCode = item.optInt("type", ValueType.DWORD.code);
                    address.note = item.optString("note", "");
                    address.timeMillis = item.optLong("time", 0);
                    if (address.address != 0) {
                        savedAddresses.add(address);
                    }
                }
            }
            // 默认进 Java 空间：类搜索 / 方法 Hook 是最常用的入口。
            space = root.optInt(KEY_SPACE, SPACE_JAVA) == SPACE_NATIVE
                    ? SPACE_NATIVE : SPACE_JAVA;
        }
    }

    private void saveLocked() {
        try {
            JSONObject root = new JSONObject();
            JSONArray array = new JSONArray();
            for (String className : followedClasses) {
                array.put(className);
            }
            root.put(KEY_FOLLOWED, array);

            JSONArray storedMethods = new JSONArray();
            for (StoredMethod method : methods.values()) {
                if (method.visible()) {
                    storedMethods.put(method.toJson());
                }
            }
            root.put(KEY_METHODS, storedMethods);

            JSONArray saved = new JSONArray();
            for (SavedAddress address : savedAddresses) {
                JSONObject item = new JSONObject();
                item.put("address", address.address);
                item.put("type", address.typeCode);
                item.put("note", address.note);
                item.put("time", address.timeMillis);
                saved.put(item);
            }
            root.put(KEY_SAVED, saved);
            root.put(KEY_SPACE, space);

            String text = root.toString();
            if (JsonFile.write(file, text)) {
                // 自己写出去的内容不打算再读一遍，直接把指纹和 mtime 记成新的。
                signature = text;
                lastModified = file.lastModified();
            }
        } catch (Throwable error) {
            Log.w(TAG, "unable to save " + file, error);
        }
    }

    public List<String> snapshotFollowedClasses() {
        synchronized (this) {
            return Collections.unmodifiableList(new ArrayList<>(followedClasses));
        }
    }
}
