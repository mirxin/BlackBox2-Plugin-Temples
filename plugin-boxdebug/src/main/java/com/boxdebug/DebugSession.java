package com.boxdebug;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.boxdebug.core.ClassSearch;
import com.boxdebug.core.HookRegistry;
import com.boxdebug.core.MemorySearch;
import com.boxdebug.core.NativeDebug;
import com.boxdebug.core.ProcessPeer;
import com.boxdebug.core.ProcessRegistry;
import com.boxdebug.core.Storage;
import com.boxdebug.floating.DebugOverlay;
import com.boxdebug.floating.VolumeKeyWatcher;
import com.boxdebug.nativebridge.NativeBridge;

import java.io.File;
import java.util.List;

/**
 * 每个访客进程只初始化一次：存储、进程注册表、DexKit 搜索、Hook 注册表、全屏浮窗和音量监听。
 *
 * <p>访客应用可能同时跑多个进程，而同一时刻只应该有一个 Debug。所以这里分两步：</p>
 * <ol>
 *   <li>构造阶段只准备好各个组件，不挂浮窗、不抢音量键；</li>
 *   <li>{@link ProcessRegistry} 选举出唯一的调试目标后，只有被选中的进程调用
 *       {@link #activate()}，才真正挂上浮窗、恢复收藏的 Hook。</li>
 * </ol>
 *
 * <p>进程不止一个时，选中的那个进程会弹出进程选择器让用户手动挑（
 * {@link ProcessRegistry#isChoicePending()}），选完写进 {@code peers/target.json}，
 * 其余进程继续安静待命。</p>
 */
public final class DebugSession {

    private static final String TAG = "BoxDebug";
    private static volatile DebugSession instance;

    private final Application application;
    private final ProcessRegistry processes;
    private final Storage storage;
    private final HookRegistry hooks;
    private final ClassSearch classSearch;
    private final DebugOverlay overlay;
    private final VolumeKeyWatcher volumeKeyWatcher;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private boolean active;
    private boolean pickerShown;
    private boolean pickerDismissed;

    private DebugSession(Application application, File pluginDir, File dataDir,
                         String packageName, String processName) {
        this.application = application;
        File stateDir = dataDir;
        if (stateDir == null) {
            stateDir = new File(application.getFilesDir(), "boxdebug");
        }
        if (!stateDir.exists() && !stateDir.mkdirs()) {
            Log.w(TAG, "cannot create state dir " + stateDir);
        }

        // native 库失败不影响 Java 空间，只是 Native 页面会显示不可用。
        NativeBridge.load(pluginDir);

        processes = new ProcessRegistry(stateDir, packageName, processName);
        storage = new Storage(stateDir);
        hooks = new HookRegistry(application, storage);
        classSearch = new ClassSearch(application);
        NativeDebug nativeDebug = new NativeDebug();
        MemorySearch memorySearch = new MemorySearch();
        overlay = new DebugOverlay(application, storage, classSearch, hooks, nativeDebug,
                memorySearch, processes);
        volumeKeyWatcher = new VolumeKeyWatcher(application,
                new VolumeKeyWatcher.Listener() {
                    @Override
                    public void onVolumeUp() {
                        // 只有调试目标进程响应音量键，别的进程即使也 Hook 了也不弹浮窗。
                        if (active) {
                            // 每次打开浮窗都对一下磁盘，别的进程写进来的收藏 / 自动 Hook
                            // 马上就能看到，不用重启。
                            storage.reloadIfModified();
                            overlay.show();
                        }
                    }

                    @Override
                    public void onVolumeDown() {
                        if (active) {
                            overlay.hide();
                        }
                    }
                });

        processes.setListener(new ProcessRegistry.Listener() {
            @Override
            public void onTargetChanged(boolean selfIsTarget) {
                onTargetElected(selfIsTarget);
            }

            @Override
            public void onPeersChanged() {
                maybeShowProcessPicker();
            }
        });
        processes.start();
    }

    public static void install(Application application, File pluginDir, File dataDir,
                               String packageName, String processName) {
        if (application == null) {
            return;
        }
        if (instance != null) {
            return;
        }
        synchronized (DebugSession.class) {
            if (instance != null) {
                return;
            }
            try {
                instance = new DebugSession(application, pluginDir, dataDir, packageName,
                        processName);
            } catch (Throwable error) {
                Log.e(TAG, "unable to install DebugSession", error);
                return;
            }
        }
        Log.i(TAG, "DebugSession installed, process=" + processName);
    }

    /** 供设置页读取当前进程信息。 */
    public ProcessRegistry processes() {
        return processes;
    }

    private void onTargetElected(boolean selfIsTarget) {
        if (selfIsTarget) {
            activate();
        } else {
            deactivate();
        }
    }

    private void activate() {
        if (active) {
            return;
        }
        active = true;
        Log.i(TAG, "this process is now the debug target: " + processes.processName());
        // 换了调试目标就重新给用户一次选择机会：上一轮关掉选择器不该影响这一轮。
        pickerShown = false;
        pickerDismissed = false;
        // 别的进程可能趁本进程待命时改过收藏 / 自动 Hook，先对齐磁盘再挂 Hook，
        // 否则这里的一次保存会把它们的改动覆盖掉。
        storage.reloadIfModified();
        volumeKeyWatcher.start();
        // 收藏的、标记过「自动 Hook」的方法在这里挂回来。
        hooks.restoreStoredHooks(classSearch, (restored, failed) -> Log.i(TAG,
                "restored " + restored + " stored hooks, " + failed + " failed"));
        maybeShowProcessPicker();
    }

    private void deactivate() {
        if (!active) {
            return;
        }
        active = false;
        Log.i(TAG, "another process took over debugging, standing by: "
                + processes.processName());
        overlay.hide();
        volumeKeyWatcher.stop();
        // 已经不是调试目标了，继续 Hook 只是在替别人的每个调用做记录。
        // Storage 里「自动 Hook」的记录保留，重新被选中时 activate() 会恢复。
        hooks.suspendAll();
        pickerShown = false;
    }

    /**
     * 有多个进程且用户还没手动选过时，浮一次进程选择器。
     *
     * <p>只在「本进程是当前目标」时弹——被选中的进程是唯一会显示浮窗的那个，让用户在别的进程里
     * 也能操作选择器会变成两个 Debug 同时存在。</p>
     */
    private void maybeShowProcessPicker() {
        if (!active || pickerShown || pickerDismissed) {
            return;
        }
        if (!processes.isChoicePending()) {
            return;
        }
        List<ProcessPeer> peers = processes.livePeers();
        if (peers.size() < 2) {
            processes.clearChoicePending();
            return;
        }
        pickerShown = true;
        mainHandler.post(() -> {
            if (!active) {
                pickerShown = false;
                return;
            }
            boolean handled = overlay.showProcessPicker(() -> {
                pickerShown = false;
                pickerDismissed = true;
            });
            if (!handled) {
                // 浮窗还没挂上（应用刚起来、Activity 还没 resume）。DebugOverlay 会在
                // resume 后自己重试，这里放开标记，让后续心跳也能再试一次。
                pickerShown = false;
            }
        });
    }
}
