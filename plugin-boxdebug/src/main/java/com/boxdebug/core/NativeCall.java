package com.boxdebug.core;

/** 一次 native hook 命中的记录：入口寄存器 + 返回值。 */
public final class NativeCall {

    public int hook;
    public long timeMillis;
    public long tid;
    public long ret;
    public final long[] args = new long[8];

    public String timeText() {
        return CallEntry.formatTime(timeMillis);
    }

    /** x0-x7 的十六进制串联。 */
    public String argsText() {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < args.length; i++) {
            if (i > 0) {
                builder.append("  ");
            }
            builder.append('x').append(i).append('=').append("0x")
                    .append(Long.toHexString(args[i]));
        }
        return builder.toString();
    }

    public String retText() {
        return "0x" + Long.toHexString(ret);
    }
}
