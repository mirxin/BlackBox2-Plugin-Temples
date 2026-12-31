package com.boxdebug.core;

/** 内存搜索 / 查看支持的值类型。code 与 native 侧的 ValueType 一致。 */
public enum ValueType {

    BYTE("字节", 1, 1),
    WORD("字", 2, 2),
    DWORD("双字", 4, 4),
    QWORD("四字", 8, 8),
    FLOAT("浮点", 10, 4),
    DOUBLE("双浮点", 11, 8),
    UTF8("文本", 12, 1);

    public final String label;
    public final int code;
    public final int byteSize;

    ValueType(String label, int code, int byteSize) {
        this.label = label;
        this.code = code;
        this.byteSize = byteSize;
    }

    public static ValueType ofCode(int code) {
        for (ValueType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return DWORD;
    }

    /** 单行输入框里的文字 -> 小端字节序列。格式不对返回 null。 */
    public byte[] encode(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            switch (this) {
                case BYTE:
                case WORD:
                case DWORD:
                case QWORD:
                    return littleEndian(parseLong(value), byteSize);
                case FLOAT:
                    return littleEndian(Float.floatToRawIntBits(Float.parseFloat(value)), 4);
                case DOUBLE:
                    return littleEndian(Double.doubleToRawLongBits(Double.parseDouble(value)), 8);
                case UTF8:
                default:
                    return value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** 把内存里的字节解释成可读的值。 */
    public String decode(byte[] data, int offset) {
        if (data == null || offset < 0 || offset + byteSize > data.length) {
            return "?";
        }
        switch (this) {
            case BYTE:
                return Integer.toString(data[offset] & 0xFF);
            case WORD:
                return Integer.toString((int) readLong(data, offset, 2));
            case DWORD:
                return Long.toString(readLong(data, offset, 4));
            case QWORD:
                return Long.toUnsignedString(readLong(data, offset, 8));
            case FLOAT:
                return Float.toString(Float.intBitsToFloat((int) readLong(data, offset, 4)));
            case DOUBLE:
                return Double.toString(Double.longBitsToDouble(readLong(data, offset, 8)));
            case UTF8:
            default: {
                int end = offset;
                while (end < data.length && data[end] != 0) {
                    end++;
                }
                return new String(data, offset, end - offset,
                        java.nio.charset.StandardCharsets.UTF_8);
            }
        }
    }

    private static long parseLong(String text) {
        String value = text.trim();
        boolean negative = value.startsWith("-");
        if (negative) {
            value = value.substring(1);
        }
        long parsed;
        if (value.startsWith("0x") || value.startsWith("0X")) {
            parsed = Long.parseUnsignedLong(value.substring(2), 16);
        } else {
            parsed = Long.parseUnsignedLong(value);
        }
        return negative ? -parsed : parsed;
    }

    private static byte[] littleEndian(long value, int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) {
            bytes[i] = (byte) ((value >>> (i * 8)) & 0xFF);
        }
        return bytes;
    }

    private static long readLong(byte[] data, int offset, int size) {
        long value = 0;
        for (int i = 0; i < size; i++) {
            value |= (long) (data[offset + i] & 0xFF) << (i * 8);
        }
        return value;
    }
}
