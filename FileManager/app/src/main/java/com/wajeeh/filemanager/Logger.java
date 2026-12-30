package com.wajeeh.filemanager;

import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class Logger {
    public static final String FILE_NAME = "FileManagerLog.txt";

    static File file() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), FILE_NAME);
    }

    public static void log(String msg) {
        write(msg);
    }

    public static void log(String msg, Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        log(msg + "\n" + sw.toString());
    }

    static synchronized boolean write(String msg) {
        try {
            File f = file();
            File dir = f.getParentFile();
            if (!dir.exists()) dir.mkdirs();
            boolean isNew = !f.exists();
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            Writer w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8");
            try {
                w.write(time + "  " + msg + "\n");
            } finally {
                w.close();
            }
            return isNew;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static synchronized void mergeOldFiles(File appFilesDir) {
        try {
            File main = file();
            File older = new File(main.getParentFile(), "FileManagerLog_old.txt");
            File[] old = {older, new File(appFilesDir, FILE_NAME),
                    new File(appFilesDir, "detail_log_old.txt"), new File(appFilesDir, "detail_log.txt")};
            File dir = main.getParentFile();
            if (!dir.exists()) dir.mkdirs();
            for (File f : old) {
                if (f.isFile() && f.canWrite() && append(f, main)) f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean append(File from, File to) {
        try {
            InputStream in = new FileInputStream(from);
            try {
                OutputStream out = new FileOutputStream(to, true);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
