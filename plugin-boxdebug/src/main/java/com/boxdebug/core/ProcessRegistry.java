package com.boxdebug.core;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 跨进程 / 跨启动的「同一时刻只有一个 Debug」协调器。
 *
 * <p>访客应用可能同时跑好几个进程（{@code com.game}、{@code com.game:remote} 之类），以前插件在
 * 每个进程里都建一套浮窗和状态文件，结果多个 Debug 同时存在、互相覆盖。这里用一份落在
 * {@code plugin-data/boxdebug/peers/} 的文件注册表来选举：每个进程定期写自己的心跳快照，
 * 只有当选 target 的那个进程才真正挂上浮窗和音量键，其余进程安静待命。</p>
 *
 * <p>不能用 {@code ActivityManager.getRunningAppProcesses()} 枚举兄弟进程——宿主的
 * {@code ActivityManagerStub} 会把整组访客进程换掉，看到的东西不可信，所以只靠文件。</p>
 */
public final class ProcessRegistry {

    private static final String TAG = "BoxDebugPeers";

    /** 心跳间隔。 */
    private static final long HEARTBEAT_MILLIS = 1500L;
    /**
     * 还没选出目标时的快速心跳间隔。
     *
     * <p>选举要等到进程表稳定下来（见 {@link #REQUIRED_STABLE_TICKS}），如果一开始就用
     * 1.5 秒的间隔，单进程应用也要等好几秒浮窗才可用。收敛阶段用短间隔尽快定下来。</p>
     */
    private static final long FAST_HEARTBEAT_MILLIS = 350L;
    /** 超过这个时长没心跳就认为进程已经没了（被冻结的后台进程也会落到这里，正好接管）。 */
    private static final long STALE_MILLIS = 6000L;

    private static final String DIR_PEERS = "peers";
    private static final String FILE_TARGET = "target.json";
    /**
     * 选举要求连续这么多轮看到同一批进程。
     *
     * <p>两个进程几乎同时启动时，第一轮可能各自只看到自己——如果立刻「认领」就会写出两个
     * target，于是同时出现两个 Debug。等一轮心跳确认彼此都在之后再选，大家都用同一份进程表，
     * 算出来的赢家自然一致。</p>
     */
    private static final int REQUIRED_STABLE_TICKS = 1;

    public interface Listener {
        /** 本进程成为 / 不再是调试目标。总在主线程回调。 */
        void onTargetChanged(boolean selfIsTarget);

        /** 存活进程列表发生变化。总在主线程回调。 */
        default void onPeersChanged() {
        }
    }

    private final File peersDir;
    private final File targetFile;
    private final Handler mainHandler;
    private final HandlerThread worker;

    private final String instanceId;
    private final int pid;
    private final String packageName;
    private final String processName;
    private final long startedAt;

    private Handler workerHandler;
    private Listener listener;
    private boolean started;
    private boolean selfIsTarget;
    private boolean targetChosenByUser;
    private boolean choicePending;
    private int lastPeerCount = -1;
    private String lastPeerSignature = "";
    private int stableTicks;
    /** 已经定下过调试目标；定下来之后心跳退回常规间隔。 */
    private boolean settled;

    private final Runnable heartbeatTask = new Runnable() {
        @Override
        public void run() {
            if (!isStarted()) {
                return;
            }
            try {
                beat();
                dropStalePeers();
                evaluate();
            } catch (Throwable error) {
                Log.w(TAG, "peer heartbeat failed", error);
            }
            Handler handler = workerHandler;
            if (handler != null && isStarted()) {
                handler.postDelayed(this, nextDelay());
            }
        }
    };

    /** 还没定下目标时用短间隔尽快收敛，定下来后回到常规心跳，省电。 */
    private long nextDelay() {
        synchronized (this) {
            if (!settled) {
                return FAST_HEARTBEAT_MILLIS;
            }
        }
        return HEARTBEAT_MILLIS;
    }

    public ProcessRegistry(File dataDir, String packageName, String processName) {
        this.peersDir = new File(dataDir, DIR_PEERS);
        this.targetFile = new File(peersDir, FILE_TARGET);
        this.packageName = packageName == null ? "" : packageName;
        this.processName = processName == null ? "" : processName;
        this.pid = android.os.Process.myPid();
        this.startedAt = System.currentTimeMillis();
        this.instanceId = pid + "-" + startedAt;
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.worker = new HandlerThread("boxdebug-peers");
    }

    public String instanceId() {
        return instanceId;
    }

    public int pid() {
        return pid;
    }

    public String packageName() {
        return packageName;
    }

    public String processName() {
        return processName;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public synchronized boolean isTarget() {
        return selfIsTarget;
    }

    /** 自动认领目标时发现有多个进程 —— UI 应该弹一次进程选择器。 */
    public synchronized boolean isChoicePending() {
        return choicePending;
    }

    public void clearChoicePending() {
        synchronized (this) {
            choicePending = false;
        }
    }

    private synchronized boolean isStarted() {
        return started;
    }

    /** 注册本进程并开始心跳。可以在任意线程调用。 */
    public void start() {
        synchronized (this) {
            if (started) {
                return;
            }
            started = true;
            worker.start();
            workerHandler = new Handler(worker.getLooper());
        }
        if (!peersDir.isDirectory() && !peersDir.mkdirs()) {
            Log.w(TAG, "unable to create " + peersDir);
        }
        workerHandler.post(heartbeatTask);
    }

    public void stop() {
        synchronized (this) {
            if (!started) {
                return;
            }
            started = false;
        }
        Handler handler = workerHandler;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        try {
            releaseIfSelf();
        } catch (Throwable error) {
            Log.w(TAG, "release on stop failed", error);
        }
        //noinspection ResultOfMethodCallIgnored
        peerFile(instanceId).delete();
        worker.quitSafely();
    }

    /** 当前存活进程列表，自己排在最前面。 */
    public List<ProcessPeer> livePeers() {
        long now = System.currentTimeMillis();
        List<ProcessPeer> peers = new ArrayList<>();
        File[] files = peersDir.listFiles();
        if (files == null) {
            return peers;
        }
        for (File file : files) {
            ProcessPeer peer = ProcessPeer.fromJson(JsonFile.read(file));
            if (peer == null || !peer.alive(now, STALE_MILLIS)) {
                continue;
            }
            peers.add(peer);
        }
        Collections.sort(peers, (left, right) -> {
            if (left.instanceId.equals(instanceId)) {
                return -1;
            }
            if (right.instanceId.equals(instanceId)) {
                return 1;
            }
            return left.processName.compareTo(right.processName);
        });
        return peers;
    }

    /** 当前有效目标的 instanceId；没有目标或目标已失效时返回 null。 */
    public String targetInstance() {
        JSONObject json = JsonFile.read(targetFile);
        if (json == null) {
            return null;
        }
        String instance = json.optString("instance", "");
        if (instance.isEmpty()) {
            return null;
        }
        long now = System.currentTimeMillis();
        ProcessPeer peer = ProcessPeer.fromJson(JsonFile.read(peerFile(instance)));
        if (peer == null || !peer.alive(now, STALE_MILLIS)) {
            return null;
        }
        return instance;
    }

    /** 当前目标是否是用户手动指定的（而不是自动认领的）。 */
    public synchronized boolean isTargetChosenByUser() {
        return targetChosenByUser && selfIsTarget;
    }

    /** 用户手动把调试目标切到另一个进程。 */
    public void selectTarget(String targetInstance) {
        if (targetInstance == null || targetInstance.isEmpty()) {
            return;
        }
        writeTarget(targetInstance, true);
        evaluate();
    }

    /** 让本进程重新认领目标，例如设置页里的「调试本进程」。 */
    public void claimSelf() {
        writeTarget(instanceId, true);
        evaluate();
    }

    private void releaseIfSelf() {
        JSONObject json = JsonFile.read(targetFile);
        if (json != null && instanceId.equals(json.optString("instance", ""))) {
            //noinspection ResultOfMethodCallIgnored
            targetFile.delete();
        }
    }

    private void beat() {
        ProcessPeer peer = new ProcessPeer(instanceId, pid, packageName, processName, startedAt,
                System.currentTimeMillis());
        JsonFile.write(peerFile(instanceId), peer.toJson().toString());
    }

    private File peerFile(String target) {
        return new File(peersDir, target + ".json");
    }

    /** 清掉已经死掉的进程快照，也包括上一代同名进程留下的文件。 */
    private void dropStalePeers() {
        File[] files = peersDir.listFiles();
        if (files == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (File file : files) {
            if (file.getName().equals(FILE_TARGET)) {
                continue;
            }
            ProcessPeer peer = ProcessPeer.fromJson(JsonFile.read(file));
            if (peer == null) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                continue;
            }
            if (peer.instanceId.equals(instanceId) || peer.alive(now, STALE_MILLIS)) {
                continue;
            }
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private void writeTarget(String target, boolean chosenByUser) {
        JSONObject json = new JSONObject();
        try {
            json.put("instance", target);
            json.put("chosen", chosenByUser);
            json.put("by", instanceId);
            json.put("updatedAt", System.currentTimeMillis());
        } catch (Throwable ignored) {
            // org.json 的 put 不会因为这些类型失败。
        }
        JsonFile.write(targetFile, json.toString());
    }

    /** 读注册表决定自己是不是目标；只在状态真的变了的时候回调 UI。 */
    private void evaluate() {
        List<ProcessPeer> peers = livePeers();
        int peerCount = peers.size();

        // 进程表要连续 REQUIRED_STABLE_TICKS 轮不变才参与选举：两个进程几乎同时起来时，
        // 第一轮可能各自只看到自己，谁先写 target 谁就独占——但那样也会写出两个目标。
        String peerSignature = signature(peers);
        if (peerSignature.equals(lastPeerSignature)) {
            if (stableTicks < REQUIRED_STABLE_TICKS + 1) {
                stableTicks++;
            }
        } else {
            lastPeerSignature = peerSignature;
            stableTicks = 0;
        }
        boolean peersSteady = stableTicks >= REQUIRED_STABLE_TICKS;

        String target = targetInstance();
        if (target == null && peerCount > 0 && peersSteady) {
            // 没有有效目标。这里不能「每个进程都认领自己」——那样会同时写出好几个目标，
            // 于是同时存在多个 Debug。改成所有进程用同一套规则算出同一个赢家。
            ProcessPeer elected = elect(peers);
            if (elected != null) {
                target = elected.instanceId;
                if (elected.instanceId.equals(instanceId)) {
                    writeTarget(instanceId, false);
                    // 写完再读一次：万一别的进程在这中间也写了 target，以文件里的为准，
                    // 免得两边都把自己当成唯一目标。
                    String confirmed = targetInstance();
                    target = confirmed == null ? instanceId : confirmed;
                }
            }
        }
        JSONObject json = JsonFile.read(targetFile);
        boolean chosenByUser = json != null && json.optBoolean("chosen", false);
        boolean nowTarget = instanceId.equals(target);
        setChosenByUser(chosenByUser);

        boolean peersChanged = peerCount != lastPeerCount;
        lastPeerCount = peerCount;

        boolean targetChanged;
        synchronized (this) {
            targetChanged = selfIsTarget != nowTarget;
            selfIsTarget = nowTarget;
            // 多进程且用户还没手动指定目标：由当前目标进程弹出选择器让用户挑。
            choicePending = nowTarget && peerCount > 1 && !chosenByUser;
            // 已经有目标（不管是不是自己）或场上就自己一个：选举收敛，心跳回到常规间隔。
            // 目标进程死掉时 targetInstance() 会重新返回 null，于是大家自动切回快心跳重新选。
            settled = target != null || peerCount <= 1;
        }

        if (targetChanged) {
            final boolean value = nowTarget;
            mainHandler.post(() -> {
                Listener current = listener;
                if (current != null) {
                    current.onTargetChanged(value);
                }
            });
        }
        if (peersChanged) {
            mainHandler.post(() -> {
                Listener current = listener;
                if (current != null) {
                    current.onPeersChanged();
                }
            });
        }
    }

    private static String signature(List<ProcessPeer> peers) {
        StringBuilder builder = new StringBuilder();
        for (ProcessPeer peer : peers) {
            builder.append(peer.instanceId).append(',');
        }
        return builder.toString();
    }

    /**
     * 在存活进程里选一个调试目标。
     *
     * <p>规则要足够稳定，让所有进程各自算都得出同一个结果：优先主进程（进程名等于包名），
     * 然后先启动的，最后比 pid。这样即使没有任何进程写 target.json，大家也不会各认各的。</p>
     */
    private static ProcessPeer elect(List<ProcessPeer> peers) {
        ProcessPeer best = null;
        for (ProcessPeer peer : peers) {
            if (best == null) {
                best = peer;
                continue;
            }
            if (compareRank(peer, best) < 0) {
                best = peer;
            }
        }
        return best;
    }

    private static int compareRank(ProcessPeer left, ProcessPeer right) {
        // 主进程优先。
        int leftMain = left.processName.equals(left.packageName) ? 0 : 1;
        int rightMain = right.processName.equals(right.packageName) ? 0 : 1;
        if (leftMain != rightMain) {
            return leftMain - rightMain;
        }
        // 先启动的优先，避免进程重启就换目标。
        if (left.startedAt != right.startedAt) {
            return left.startedAt < right.startedAt ? -1 : 1;
        }
        if (left.pid != right.pid) {
            return left.pid < right.pid ? -1 : 1;
        }
        return left.instanceId.compareTo(right.instanceId);
    }

    private synchronized void setChosenByUser(boolean value) {
        targetChosenByUser = value;
    }
}
