package com.wajeeh.fmpdf;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * Keeps one text report for every time the text of a PDF is read. Every page is written at once,
 * so the report survives if the app is closed in the middle. Logging never throws.
 */
public final class OcrLog {

    private static final String END = "=== END OF THIS PDF ===";
    private static final long MAX_TOTAL = 20L * 1024 * 1024;

    private OcrLog() { }

    public static final class Run {
        private final File file;
        private final int[] counts = new int[OcrQuality.Status.values().length];
        private int total = -1, done, ocrPages, textPages, ocrOk, ocrFailed;
        private boolean ended;

        private Run(File file) { this.file = file; }

        public synchronized void pageCount(int n) {
            total = n;
            write("Total pages: " + n + "\n");
        }

        /** Writes one page. engine is null when the text was already inside the PDF (no OCR). */
        public synchronized void page(int number, String text, String engine, String failure,
                                      double ink, long millis, String detail) {
            if (file == null) return;
            try {
                boolean ocr = engine != null;
                OcrQuality.Result r = OcrQuality.check(text, failure, ink, ocr);
                counts[r.status.ordinal()]++;
                done++;
                if (ocr) {
                    ocrPages++;
                    if (r.status == OcrQuality.Status.READABLE || r.status == OcrQuality.Status.PARTIAL) ocrOk++;
                    else if (r.status != OcrQuality.Status.EMPTY) ocrFailed++;
                } else if (failure == null) {
                    textPages++;
                }
                StringBuilder s = new StringBuilder();
                s.append("\n--- Page ").append(number).append(" ---\n");
                s.append("Status: ").append(r.status.label).append('\n');
                s.append("Reason: ").append(r.reason).append('\n');
                s.append("Method: ").append(ocr ? "OCR, " + engine
                        : failure == null ? "Text stored inside the PDF (no OCR needed)" : "Not read").append('\n');
                s.append("Language: ").append(r.language).append('\n');
                if (detail != null && detail.length() > 0) s.append("Details: ").append(detail).append('\n');
                s.append("Time taken: ").append(millis / 1000).append('.').append(millis % 1000 / 100).append(" seconds\n");
                String t = text == null ? "" : text.trim();
                s.append("Characters: ").append(t.length()).append('\n');
                s.append("Result text:\n").append(t.length() == 0 ? "(nothing)" : t).append('\n');
                write(s.toString());
            } catch (Throwable ignored) {
                // the report must never stop the reading
            }
        }

        /** Writes the summary. problem is null when every page was processed. */
        public synchronized void finish(String problem) {
            if (ended) return;
            ended = true;
            StringBuilder s = new StringBuilder("\n=== SUMMARY ===\n");
            if (problem != null) s.append("Stopped early. Reason: ").append(problem).append('\n');
            s.append("Total pages: ").append(total < 0 ? "unknown (the PDF could not be read)" : String.valueOf(total)).append('\n');
            s.append("Pages processed: ").append(done).append('\n');
            if (total >= 0) s.append("Pages not processed: ").append(Math.max(0, total - done)).append('\n');
            s.append("Pages with text already in the PDF: ").append(textPages).append('\n');
            s.append("Pages that needed OCR: ").append(ocrPages).append('\n');
            s.append("OCR succeeded (readable or partly readable): ").append(ocrOk).append('\n');
            s.append("OCR failed (nothing or unreadable): ").append(ocrFailed).append('\n');
            for (OcrQuality.Status st : OcrQuality.Status.values()) {
                s.append(st.label).append(": ").append(counts[st.ordinal()]).append('\n');
            }
            s.append("Finished: ").append(now()).append('\n').append(END).append('\n');
            write(s.toString());
        }

        private void write(String s) {
            if (file == null) return;
            try {
                append(file, s);
            } catch (Throwable ignored) {
            }
        }
    }

    /** dir null means logging is switched off: the returned Run writes nothing. */
    public static Run start(File dir, String name, String path) {
        if (dir == null) return new Run(null);
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        try {
            dir.mkdirs();
            prune(dir);
        } catch (Throwable ignored) {
        }
        Run run = new Run(new File(dir, "ocr_" + stamp + ".txt"));
        run.write("\n==============================\nPDF file name: " + name + "\nLocation: " + path
                + "\nStarted: " + now() + "\n");
        return run;
    }

    /** Puts all reports into one file, oldest first. Returns the number of reports (0: nothing written). */
    public static int combine(File dir, File out, String header) throws IOException {
        File[] files = list(dir);
        if (files.length == 0) return 0;
        OutputStream o = new FileOutputStream(out);
        try {
            // the mark at the start makes every text app show Urdu correctly
            o.write(("\uFEFFOCR LOGS\nCreated: " + now() + "\n" + header + "\nNumber of PDF readings: " + files.length
                    + "\nNote: the status of each page is an automatic estimate. It cannot prove that no word is "
                    + "wrong or missing.\n").getBytes("UTF-8"));
            byte[] buffer = new byte[16384];
            byte[] end = END.getBytes("UTF-8");
            for (File f : files) {
                StringBuilder tail = new StringBuilder();
                InputStream in = new FileInputStream(f);
                try {
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        o.write(buffer, 0, n);
                        tail.append(new String(buffer, 0, n, "ISO-8859-1"));
                        if (tail.length() > 200) tail.delete(0, tail.length() - 200);
                    }
                } finally {
                    in.close();
                }
                if (tail.indexOf(new String(end, "ISO-8859-1")) < 0) {
                    o.write("\n(No summary: the reading is still running, or the app was closed before it ended.)\n"
                            .getBytes("UTF-8"));
                }
            }
        } finally {
            o.close();
        }
        return files.length;
    }

    private static File[] list(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return new File[0];
        Arrays.sort(files);
        return files;
    }

    /** Old reports are removed only when all of them together are very large. */
    private static void prune(File dir) {
        File[] files = list(dir);
        long sum = 0;
        for (File f : files) sum += f.length();
        for (int i = 0; i < files.length - 1 && sum > MAX_TOTAL; i++) {
            sum -= files[i].length();
            files[i].delete();
        }
    }

    private static void append(File f, String s) throws IOException {
        OutputStream o = new FileOutputStream(f, true);
        try {
            o.write(s.getBytes("UTF-8"));
        } finally {
            o.close();
        }
    }

    private static String now() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date());
    }
}
