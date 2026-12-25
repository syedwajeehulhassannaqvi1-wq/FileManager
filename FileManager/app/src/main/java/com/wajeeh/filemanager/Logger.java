package com.wajeeh.filemanager;

import android.os.Environment;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Writes a log file to Documents/FileManagerLog.txt so errors can be sent for fixing. */
public class Logger {
    public static final String FILE_NAME = "FileManagerLog.txt";

    public static synchronized void log(String msg) {
        try {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, FILE_NAME);
            if (f.exists() && f.length() > 1024 * 1024) {
                File old = new File(dir, "FileManagerLog_old.txt");
                if (old.exists()) old.delete();
                f.renameTo(old);
                f = new File(dir, FILE_NAME);
            }
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            FileWriter w = new FileWriter(f, true);
            w.write(time + "  " + msg + "\n");
            w.close();
        } catch (Throwable ignored) {
            // logging must never crash the app
        }
    }

    public static void log(String msg, Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        log(msg + "\n" + sw.toString());
    }
}
