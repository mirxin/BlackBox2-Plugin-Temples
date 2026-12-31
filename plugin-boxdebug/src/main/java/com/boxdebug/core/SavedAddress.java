package com.boxdebug.core;

/** 用户记录下来的一个内存地址。 */
public final class SavedAddress {

    public long address;
    public int typeCode = ValueType.DWORD.code;
    public String note = "";
    public long timeMillis;

    public SavedAddress() {
    }

    public SavedAddress(long address, ValueType type, String note) {
        this.address = address;
        this.typeCode = type.code;
        this.note = note == null ? "" : note;
        this.timeMillis = System.currentTimeMillis();
    }

    public ValueType type() {
        return ValueType.ofCode(typeCode);
    }

    public String addressText() {
        return "0x" + Long.toHexString(address);
    }

    public String title() {
        return note.isEmpty() ? (type().label + "  " + addressText()) : note;
    }
}
