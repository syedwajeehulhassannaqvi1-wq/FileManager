package com.wajeeh.fmpdf;

import java.io.File;
import java.nio.file.Files;

public class OcrLogTests {
    static int checks, failures;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) { failures++; System.out.println("FAILED: " + what); }
    }

    static OcrQuality.Status status(String t, String failure, double ink) {
        return OcrQuality.check(t, failure, ink, true).status;
    }

    public static void main(String[] args) throws Exception {
        check(status("یہ ایک کتاب ہے اور اس میں بہت کچھ ہے اور وہ بھی ہمارے لیے ہے", null, 0.05) == OcrQuality.Status.READABLE, "urdu readable");
        check(status("یہ ایک کتاب ہے", null, 0.2) == OcrQuality.Status.PARTIAL, "much ink, little text");
        check(status("ب ٹ قگ ںں ل م ثص ضط فق ڈ ر", null, 0.05) == OcrQuality.Status.UNREADABLE, "urdu garbage");
        check(status("The boy went to the market and bought some bread today", null, 0.05) == OcrQuality.Status.READABLE, "english");
        check(status("Th3 b0y w|nt t0 th# mrkt xqzt", null, 0.05) == OcrQuality.Status.UNREADABLE, "english garbage");
        check(status("", null, 0.0) == OcrQuality.Status.EMPTY, "blank");
        check(status("", null, 0.1) == OcrQuality.Status.FAILED, "ink but nothing");
        check(status("", "Not enough memory", -1) == OcrQuality.Status.FAILED, "failure");
        check(OcrQuality.check("یہ ہے اور وہ ہے", null, 0.1, true).language.equals("Urdu"), "language");

        File dir = Files.createTempDirectory("ocrlog").toFile();
        File out = new File(dir.getParentFile(), "all_" + System.nanoTime() + ".txt");
        check(OcrLog.combine(new File(dir, "none"), out, "") == 0, "no logs");
        OcrLog.Run a = OcrLog.start(dir, "اردو.pdf", "/x/اردو.pdf");
        a.pageCount(3);
        a.page(1, "یہ ایک کتاب ہے", "Arabic / Urdu reader", null, 0.05, 1500, "");
        a.page(2, "", "Arabic / Urdu reader", "Not enough memory to read this page", -1, 10, "");
        a.page(3, "", "English reader", null, 0, 10, "");
        a.finish(null);
        Thread.sleep(5);
        OcrLog.Run b = OcrLog.start(dir, "second.pdf", "/x/second.pdf");
        b.pageCount(9);
        check(OcrLog.combine(dir, out, "Phone: test") == 2, "two reports");
        String s = new String(Files.readAllBytes(out.toPath()), "UTF-8");
        for (String want : new String[]{"اردو.pdf", "second.pdf", "Total pages: 3", "Not enough memory to read this page",
                "OCR succeeded (readable or partly readable): 1", "OCR failed (nothing or unreadable): 1",
                "Empty Page: 1", "No summary", "یہ ایک کتاب ہے"}) {
            check(s.contains(want), "report has " + want);
        }
        check(s.indexOf("No summary") > s.indexOf("second.pdf"), "only the unfinished one");
        OcrLog.Run off = OcrLog.start(null, "off.pdf", "/x/off.pdf");
        off.pageCount(1);
        off.page(1, "text", null, null, -1, 1, "");
        off.finish(null);
        check(dir.listFiles().length == 2, "logging off writes nothing");
        System.out.println("OCR log tests: " + checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }
}
