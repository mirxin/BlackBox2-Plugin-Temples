package com.boxdebug.core;

import org.luckypray.dexkit.result.MethodData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import xin.micro.blackbox.lsplant.HookHandle;

/** 一个被 Hook 的方法及其运行期调用记录。 */
public final class HookRecord {

    private static final int MAX_CALLS = 200;

    public final String key;
    public final String className;
    public final String methodName;
    public final String returnTypeName;
    public final List<String> paramTypeNames;
    public final boolean constructor;
    public final boolean staticInitializer;
    public final MethodData methodData;

    private final List<CallEntry> calls = new ArrayList<>();
    private volatile HookHandle handle;

    public HookRecord(MethodData methodData) {
        this.methodData = methodData;
        this.key = methodData.getDescriptor();
        this.className = methodData.getDeclaredClassName();
        this.methodName = methodData.getMethodName();
        this.returnTypeName = methodData.getReturnTypeName();
        this.paramTypeNames = Collections.unmodifiableList(
                new ArrayList<>(methodData.getParamTypeNames()));
        this.constructor = methodData.isConstructor();
        this.staticInitializer = methodData.isStaticInitializer();
    }

    void setHandle(HookHandle handle) {
        this.handle = handle;
    }

    public HookHandle getHandle() {
        return handle;
    }

    public void addCall(Object[] args) {
        String argsText = ArgsFormatter.format(args);
        String stackText = buildStack();
        CallEntry entry = new CallEntry(System.currentTimeMillis(), argsText, stackText,
                Thread.currentThread().getName());
        synchronized (calls) {
            calls.add(0, entry);
            while (calls.size() > MAX_CALLS) {
                calls.remove(calls.size() - 1);
            }
        }
    }

    public List<CallEntry> snapshotCalls() {
        synchronized (calls) {
            return new ArrayList<>(calls);
        }
    }

    public void clearCalls() {
        synchronized (calls) {
            calls.clear();
        }
    }

    public int getCallCount() {
        synchronized (calls) {
            return calls.size();
        }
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
        StringBuilder builder = new StringBuilder();
        builder.append(constructor ? "<init>" : methodName);
        builder.append('(');
        builder.append(TypeNames.joinSimple(paramTypeNames));
        builder.append(')');
        return builder.toString();
    }

    public String fullSignature() {
        return methodData.toString();
    }

    private static String buildStack() {
        StackTraceElement[] frames = Thread.currentThread().getStackTrace();
        StringBuilder builder = new StringBuilder();
        int count = 0;
        for (StackTraceElement frame : frames) {
            String frameClass = frame.getClassName();
            if (frameClass.startsWith("com.boxdebug.")
                    || frameClass.startsWith("xin.micro.blackbox.lsplant.")
                    || frameClass.startsWith("java.lang.Thread")
                    || frameClass.startsWith("java.lang.reflect.")) {
                continue;
            }
            builder.append("\tat ").append(frame).append('\n');
            count++;
            if (count >= 60) {
                break;
            }
        }
        return count == 0 ? "(无可用堆栈)" : builder.toString();
    }
}
