package com.boxdebug.core;

/** 一个已加载的 so（或匿名 ELF 映射）。 */
public final class SoModule {

    public String name = "";
    public String path = "";
    public long base;
    public long size;

    public String displayName() {
        return name.isEmpty() ? path : name;
    }

    public String rangeText() {
        return "0x" + Long.toHexString(base) + "-" + "0x" + Long.toHexString(base + size);
    }

    public String sizeText() {
        if (size <= 0) {
            return "?";
        }
        if (size >= 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.1f MB", size / 1024d / 1024d);
        }
        return (size / 1024L) + " KB";
    }
}
