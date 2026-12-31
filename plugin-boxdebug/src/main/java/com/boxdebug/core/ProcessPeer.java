package com.boxdebug.core;

import org.json.JSONObject;

/**
 * 跨进程注册表里的一个访客进程快照（{@code plugin-data/boxdebug/peers/} 下的一份 json）。
 *
 * <p>插件在每个访客进程里都有一份实例，用这个快照互相看见：谁还在跑、谁是当前唯一的
 * 调试目标。{@code instanceId} 由 pid + 启动时间组成，进程重启后一定不同，因此可以直接
 * 用它区分「同一个进程名的上一代实例」。</p>
 */
public final class ProcessPeer {

    public final String instanceId;
    public final int pid;
    public final String packageName;
    public final String processName;
    public final long startedAt;
    public final long heartbeatAt;

    public ProcessPeer(String instanceId, int pid, String packageName, String processName,
                       long startedAt, long heartbeatAt) {
        this.instanceId = instanceId == null ? "" : instanceId;
        this.pid = pid;
        this.packageName = packageName == null ? "" : packageName;
        this.processName = processName == null ? "" : processName;
        this.startedAt = startedAt;
        this.heartbeatAt = heartbeatAt;
    }

    /** 进程名；访客主进程的进程名与包名相同，这时只显示包名。 */
    public String title() {
        if (!processName.isEmpty() && !processName.equals(packageName)) {
            return processName;
        }
        if (!packageName.isEmpty()) {
            return packageName;
        }
        return processName.isEmpty() ? "未知进程" : processName;
    }

    /** 副标题：包名 + pid + 存活时长。 */
    public String summary() {
        StringBuilder builder = new StringBuilder();
        builder.append(packageName.isEmpty() ? "未知包名" : packageName);
        builder.append("  ·  pid ").append(pid);
        return builder.toString();
    }

    public boolean alive(long now, long staleMillis) {
        return now - heartbeatAt <= staleMillis;
    }

    public boolean isSelf(ProcessRegistry registry) {
        return registry != null && registry.instanceId().equals(instanceId);
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("instance", instanceId);
            json.put("pid", pid);
            json.put("package", packageName);
            json.put("process", processName);
            json.put("startedAt", startedAt);
            json.put("heartbeatAt", heartbeatAt);
        } catch (Throwable ignored) {
            // org.json 的 put 不会因为这些类型失败。
        }
        return json;
    }

    public static ProcessPeer fromJson(JSONObject json) {
        if (json == null) {
            return null;
        }
        String instance = json.optString("instance", "");
        int pid = json.optInt("pid", 0);
        if (instance.isEmpty() || pid <= 0) {
            return null;
        }
        return new ProcessPeer(instance, pid, json.optString("package", ""),
                json.optString("process", ""), json.optLong("startedAt", 0),
                json.optLong("heartbeatAt", 0));
    }
}
