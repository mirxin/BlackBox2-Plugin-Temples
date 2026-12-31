package com.boxdebug.core;

import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 小 json 文件的读写。
 *
 * <p>几个插件实例（同一访客应用的不同进程）会同时写同一批文件，所以写入统一走
 * 「先写进程私有的 tmp，再 rename」的原子替换，临时文件名里带 pid，避免互相覆盖。</p>
 */
final class JsonFile {

    private static final String TAG = "BoxDebugJson";

    private JsonFile() {
    }

    static JSONObject read(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable error) {
            Log.w(TAG, "unable to read " + file, error);
            return null;
        }
    }

    static boolean write(File file, String text) {
        if (file == null || text == null) {
            return false;
        }
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                Log.w(TAG, "unable to create " + parent);
                return false;
            }
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            File temporary = new File(file.getAbsolutePath() + "."
                    + android.os.Process.myPid() + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
                output.flush();
            }
            if (temporary.renameTo(file)) {
                return true;
            }
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(bytes);
                output.flush();
            }
            //noinspection ResultOfMethodCallIgnored
            temporary.delete();
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "unable to write " + file, error);
            return false;
        }
    }
}
