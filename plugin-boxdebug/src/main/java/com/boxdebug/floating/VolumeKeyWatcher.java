package com.boxdebug.floating;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import java.lang.reflect.Method;

import xin.micro.blackbox.lsplant.HookCallback;
import xin.micro.blackbox.lsplant.HookHandle;
import xin.micro.blackbox.lsplant.LSPlantHook;

/**
 * 音量键监听。
 *
 * <p>首选 Hook {@link Activity#dispatchKeyEvent(KeyEvent)}，能精确区分音量上 / 下；
 * 浮窗获得焦点时按键可能不再进入 Activity，因此额外监听系统音量变化广播作为兜底。</p>
 */
public final class VolumeKeyWatcher {

    private static final String TAG = "BoxDebugVolume";

    private static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String EXTRA_VOLUME_STREAM_VALUE =
            "android.media.EXTRA_VOLUME_STREAM_VALUE";
    private static final String EXTRA_PREV_VOLUME_STREAM_VALUE =
            "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE";
    private static final long DUPLICATE_KEY_WINDOW_MS = 500;

    public interface Listener {
        void onVolumeUp();

        void onVolumeDown();
    }

    private final Application application;
    private final Listener listener;

    private HookHandle hookHandle;
    private boolean started;
    private boolean receiverRegistered;
    private volatile long lastKeyEventAt;

    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_VOLUME_CHANGED.equals(intent.getAction())) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now - lastKeyEventAt < DUPLICATE_KEY_WINDOW_MS) {
                return;
            }
            int previous = intent.getIntExtra(EXTRA_PREV_VOLUME_STREAM_VALUE, -1);
            int current = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1);
            if (previous < 0 || current < 0 || current == previous) {
                return;
            }
            if (current > previous) {
                try {
                    listener.onVolumeUp();
                } catch (Throwable error) {
                    Log.w(TAG, "volume up listener failed", error);
                }
            } else {
                try {
                    listener.onVolumeDown();
                } catch (Throwable error) {
                    Log.w(TAG, "volume down listener failed", error);
                }
            }
        }
    };

    public VolumeKeyWatcher(Application application, Listener listener) {
        this.application = application;
        this.listener = listener;
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        installKeyHook();
        registerVolumeReceiver();
    }

    public void stop() {
        if (!started) {
            return;
        }
        started = false;
        if (hookHandle != null) {
            try {
                hookHandle.unhook();
            } catch (Throwable error) {
                Log.w(TAG, "unhook dispatchKeyEvent failed", error);
            }
            hookHandle = null;
        }
        if (receiverRegistered) {
            try {
                application.unregisterReceiver(volumeReceiver);
            } catch (Throwable error) {
                Log.w(TAG, "unregister volume receiver failed", error);
            }
            receiverRegistered = false;
        }
    }

    private void installKeyHook() {
        try {
            Method method = Activity.class.getDeclaredMethod("dispatchKeyEvent",
                    KeyEvent.class);
            method.setAccessible(true);
            hookHandle = LSPlantHook.hookMethod(method, new HookCallback() {
                @Override
                public Object onHooked(HookHandle handle, Object receiver, Object[] args)
                        throws Throwable {
                    handleKeyEvent(args);
                    return handle.invokeOriginal(receiver, args);
                }
            });
        } catch (Throwable error) {
            Log.w(TAG, "hook dispatchKeyEvent failed, rely on volume broadcast", error);
        }
    }

    private void handleKeyEvent(Object[] args) {
        if (args == null || args.length == 0 || !(args[0] instanceof KeyEvent)) {
            return;
        }
        KeyEvent event = (KeyEvent) args[0];
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) {
            return;
        }
        int keyCode = event.getKeyCode();
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP
                && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return;
        }
        lastKeyEventAt = SystemClock.uptimeMillis();
        try {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                listener.onVolumeUp();
            } else {
                listener.onVolumeDown();
            }
        } catch (Throwable error) {
            // 监听器异常不能影响原音量键逻辑，否则会破坏下层应用的音量控制。
            Log.w(TAG, "volume key listener failed", error);
        }
    }

    private void registerVolumeReceiver() {
        try {
            IntentFilter filter = new IntentFilter(ACTION_VOLUME_CHANGED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // 这是系统保护广播，必须显式声明接收 exported 广播。
                application.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                application.registerReceiver(volumeReceiver, filter);
            }
            receiverRegistered = true;
        } catch (Throwable error) {
            Log.w(TAG, "register volume receiver failed", error);
        }
    }
}
