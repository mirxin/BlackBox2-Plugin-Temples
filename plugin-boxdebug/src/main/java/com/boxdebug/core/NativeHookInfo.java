package com.boxdebug.core;

/** 一条已安装的 native hook。 */
public final class NativeHookInfo {

    public int id;
    public long target;
    public String name = "";
    public String module = "";
    public long calls;

    public String displayName() {
        return name == null || name.isEmpty() ? ("sub_" + Long.toHexString(target)) : name;
    }
}
