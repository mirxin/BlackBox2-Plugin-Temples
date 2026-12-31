package com.boxdebug.core;

/** /proc/self/maps 里的一段映射。 */
public final class MemoryRegion {

    public long start;
    public long end;
    public boolean readable;
    public boolean writable;
    public boolean executable;
    public String path = "";

    public long size() {
        return end - start;
    }

    public String permText() {
        return new StringBuilder(3)
                .append(readable ? 'r' : '-')
                .append(writable ? 'w' : '-')
                .append(executable ? 'x' : '-')
                .toString();
    }

    public String rangeText() {
        return "0x" + Long.toHexString(start) + "-0x" + Long.toHexString(end);
    }

    public boolean contains(long address) {
        return address >= start && address < end;
    }

    /** 搜索时要覆盖的区间名：有路径用文件名，否则用 anon。 */
    public String label() {
        if (path == null || path.isEmpty()) {
            return "anon";
        }
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }
}
