package com.boxdebug.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 一次方法调用的日志快照。 */
public final class CallEntry {

    public final long timeMillis;
    public final String timeText;
    public final String argsText;
    public final String stackText;
    public final String threadName;

    public CallEntry(long timeMillis, String argsText, String stackText, String threadName) {
        this.timeMillis = timeMillis;
        this.timeText = formatTime(timeMillis);
        this.argsText = argsText;
        this.stackText = stackText;
        this.threadName = threadName;
    }

    /** HH:mm:ss，native hook 记录也用同一个格式。 */
    public static String formatTime(long timeMillis) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(timeMillis));
    }
}
