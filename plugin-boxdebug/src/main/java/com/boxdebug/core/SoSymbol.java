package com.boxdebug.core;

/** so 里的一个符号（导出符号或未 strip 的本地符号）。 */
public final class SoSymbol {

    public String name = "";
    public long address;
    public long size;
    public int bind;
    public int type;

    /** GLOBAL / WEAK / LOCAL。 */
    public String bindText() {
        switch (bind) {
            case 1:
                return "GLOBAL";
            case 2:
                return "WEAK";
            default:
                return "LOCAL";
        }
    }

    /** FUNC / OBJECT / 其他。 */
    public String typeText() {
        switch (type) {
            case 2:
                return "FUNC";
            case 1:
                return "OBJECT";
            case 3:
                return "SECTION";
            default:
                return "OTHER";
        }
    }

    public boolean isFunction() {
        return type == 2;
    }

    public String addressText() {
        return "0x" + Long.toHexString(address);
    }

    public String detailText() {
        StringBuilder builder = new StringBuilder();
        builder.append(typeText()).append(" · ").append(bindText());
        if (size > 0) {
            builder.append(" · ").append(size).append(" 字节");
        }
        return builder.toString();
    }
}
