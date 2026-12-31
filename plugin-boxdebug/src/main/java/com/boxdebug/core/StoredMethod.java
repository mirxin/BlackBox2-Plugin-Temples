package com.boxdebug.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.result.MethodData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 收藏到磁盘上的一个方法。
 *
 * <p>跨启动恢复时手里只有 dex 里的描述符（宿主还没加载访客的类），所以这里只保存
 * 「怎么再找到它」的信息：所属类全名 + 方法描述符 + 显示用的类型名。真正 Hook 之前会用
 * DexKit 重新解析成 {@link MethodData}。</p>
 *
 * <p>两个互相独立的标记：</p>
 * <ul>
 *   <li>{@code favorite}：用户点了「收藏方法」，只是收藏，不一定会 Hook；</li>
 *   <li>{@code autoHook}：用户 Hook 过它，下次启动（本进程成为调试目标时）自动恢复。</li>
 * </ul>
 */
public final class StoredMethod {

    public final String className;
    public final String methodName;
    public final String descriptor;
    public final String returnTypeName;
    public final List<String> paramTypeNames;
    public final boolean constructor;
    public final long timeMillis;

    /** 是否被用户收藏；由 Storage 在读改写时更新。 */
    public boolean favorite;
    /** 是否需要在启动时自动恢复 Hook；由 Storage 在读改写时更新。 */
    public boolean autoHook;

    public StoredMethod(String className, String methodName, String descriptor,
                        String returnTypeName, List<String> paramTypeNames, boolean constructor,
                        boolean favorite, boolean autoHook, long timeMillis) {
        this.className = className == null ? "" : className;
        this.methodName = methodName == null ? "" : methodName;
        this.descriptor = descriptor == null ? "" : descriptor;
        this.returnTypeName = returnTypeName == null ? "" : returnTypeName;
        this.paramTypeNames = paramTypeNames == null
                ? Collections.unmodifiableList(new ArrayList<String>())
                : Collections.unmodifiableList(new ArrayList<>(paramTypeNames));
        this.constructor = constructor;
        this.favorite = favorite;
        this.autoHook = autoHook;
        this.timeMillis = timeMillis;
    }

    public static StoredMethod from(MethodData methodData) {
        if (methodData == null) {
            return null;
        }
        List<String> params;
        String returnType;
        try {
            params = methodData.getParamTypeNames();
            returnType = methodData.getReturnTypeName();
        } catch (Throwable error) {
            params = null;
            returnType = "";
        }
        return new StoredMethod(methodData.getDeclaredClassName(), methodData.getMethodName(),
                methodData.getDescriptor(), returnType, params, methodData.isConstructor(),
                false, false, System.currentTimeMillis());
    }

    public StoredMethod copy() {
        return new StoredMethod(className, methodName, descriptor, returnTypeName, paramTypeNames,
                constructor, favorite, autoHook, timeMillis);
    }

    /** 是否还值得留在磁盘上：收藏过，或需要自动恢复 Hook。 */
    public boolean visible() {
        return favorite || autoHook;
    }

    public String displayName() {
        StringBuilder builder = new StringBuilder(className);
        builder.append(':');
        builder.append(constructor ? "<init>" : methodName);
        builder.append('(');
        builder.append(TypeNames.joinSimple(paramTypeNames));
        builder.append(')');
        return builder.toString();
    }

    public String shortSignature() {
        StringBuilder builder = new StringBuilder(constructor ? "<init>" : methodName);
        builder.append('(');
        builder.append(TypeNames.joinSimple(paramTypeNames));
        builder.append(')');
        return builder.toString();
    }

    /** 界面上的一句话状态，例如「已收藏 · 自动 Hook」。 */
    public String stateText() {
        if (favorite && autoHook) {
            return "已收藏 · 启动自动 Hook";
        }
        if (autoHook) {
            return "启动自动 Hook";
        }
        return favorite ? "已收藏" : "未收藏";
    }

    public JSONObject toJson() {
        JSONObject json = new JSONObject();
        try {
            json.put("class", className);
            json.put("name", methodName);
            json.put("descriptor", descriptor);
            json.put("return", returnTypeName);
            JSONArray params = new JSONArray();
            for (String param : paramTypeNames) {
                params.put(param);
            }
            json.put("params", params);
            json.put("ctor", constructor);
            json.put("favorite", favorite);
            json.put("autoHook", autoHook);
            json.put("time", timeMillis);
        } catch (Throwable ignored) {
            // org.json 的 put 不会因为这些类型失败。
        }
        return json;
    }

    public static StoredMethod fromJson(JSONObject json) {
        if (json == null) {
            return null;
        }
        String className = json.optString("class", "");
        String descriptor = json.optString("descriptor", "");
        if (className.isEmpty() || descriptor.isEmpty()) {
            return null;
        }
        List<String> params = new ArrayList<>();
        JSONArray array = json.optJSONArray("params");
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i, "");
                if (!value.isEmpty()) {
                    params.add(value);
                }
            }
        }
        return new StoredMethod(className, json.optString("name", ""), descriptor,
                json.optString("return", ""), params, json.optBoolean("ctor", false),
                json.optBoolean("favorite", false), json.optBoolean("autoHook", false),
                json.optLong("time", 0));
    }
}
