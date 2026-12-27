package com.wajeeh.fmplayer;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Tests of the subtitle reader, text decoding and subtitle finder. Run with run_tests.sh. */
public class SubtitleTests {

    static int checks = 0, failures = 0;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL: " + what);
        }
    }

    static byte[] utf8(String s) throws Exception {
        return s.getBytes("UTF-8");
    }

    public static void main(String[] args) throws Exception {
        times();
        srt();
        vtt();
        ass();
        decoding();
        lookup();
        samples();
        finder();
        names();
        System.out.println("Subtitle tests: " + checks + " checks, " + failures + " failures");
        if (failures > 0) System.exit(1);
    }

    static void times() {
        check(SubtitleParser.parseTime("00:00:01,500") == 1500, "srt time");
        check(SubtitleParser.parseTime("01:02:03.456") == 3723456, "vtt time with hours");
        check(SubtitleParser.parseTime("02:03.456") == 123456, "vtt time without hours");
        check(SubtitleParser.parseTime("0:00:01.50") == 1500, "ass time (centiseconds)");
        check(SubtitleParser.parseTime("0:00:01.5") == 1500, "one digit fraction");
        check(SubtitleParser.parseTime("00:00:01,5001") == 1500, "extra digits are cut");
        check(SubtitleParser.parseTime("abc") == -1, "not a time");
        check(SubtitleParser.parseTime("") == -1, "empty is not a time");
        check(SubtitleParser.parseTime("1:2:3:4") == -1, "four parts");
        check(SubtitleParser.parseTime("10:00:00,000") == 36000000, "ten hours");
    }

    static void srt() throws Exception {
        String s = "1\r\n00:00:01,000 --> 00:00:03,500\r\nHello <i>world</i>\r\nsecond line\r\n\r\n"
                + "2\r\n00:00:04,000 --> 00:00:06,000\r\n<font color=\"#ff0000\">Red</font> &amp; {\\an8}top\r\n\r\n"
                + "3\r\n00:00:07,000 --> 00:00:08,000\r\nمرحبا بالعالم\r\n\r\n";
        SubtitleTrack t = SubtitleParser.parse(utf8("\uFEFF" + s), "a.srt", "");
        check(t != null && t.size() == 3, "srt: three cues");
        check("Hello world\nsecond line".equals(t.textAt(1000)), "srt: tags removed, two lines, start inclusive");
        check(t.textAt(999) == null, "srt: nothing before the start");
        check("Hello world\nsecond line".equals(t.textAt(3499)), "srt: last ms of the cue");
        check(t.textAt(3500) == null, "srt: end is exclusive");
        check("Red & top".equals(t.textAt(4500)), "srt: font tag, entity and ASS code removed");
        check("مرحبا بالعالم".equals(t.textAt(7500)), "srt: Arabic text");

        // empty lines missing between the cues
        String bad = "1\n00:00:01,000 --> 00:00:02,000\nOne\n2\n00:00:03,000 --> 00:00:04,000\nTwo\n";
        SubtitleTrack b = SubtitleParser.parseText(bad, "x.srt");
        check(b != null && b.size() == 2 && "One".equals(b.textAt(1500)) && "Two".equals(b.textAt(3500)),
                "srt: cues without empty line between them");

        // numbers inside a text must stay
        String num = "1\n00:00:01,000 --> 00:00:02,000\n2024\nyear\n\n";
        SubtitleTrack n = SubtitleParser.parseText(num, "x.srt");
        check(n != null && "2024\nyear".equals(n.textAt(1500)), "srt: a number line inside the text stays");

        check(SubtitleParser.parseText("just some text\nno times", "x.srt") == null, "no cues gives null");
        check(SubtitleParser.parseText("", "x.srt") == null, "empty file gives null");
        // time order is repaired
        String order = "1\n00:00:09,000 --> 00:00:10,000\nLate\n\n2\n00:00:01,000 --> 00:00:02,000\nEarly\n\n";
        SubtitleTrack o = SubtitleParser.parseText(order, "x.srt");
        check(o.get(0).text.equals("Early"), "srt: cues are sorted by time");
        // end before start
        String rev = "1\n00:00:05,000 --> 00:00:04,000\nOops\n\n";
        SubtitleTrack r = SubtitleParser.parseText(rev, "x.srt");
        check(r != null && "Oops".equals(r.textAt(5500)), "srt: end before start gets a default length");
    }

    static void vtt() {
        String v = "WEBVTT - title\n\nNOTE this is a comment\nwith two lines\n\nSTYLE\n::cue { color: red }\n\n"
                + "intro\n00:01.000 --> 00:03.000 align:start position:10%\n<v Roger>Hello</v> <c.yellow>there</c>\n\n"
                + "00:04.000 --> 00:05.000\nFirst <00:04.500>second\n\n"
                + "01:00:00.000 --> 01:00:01.000\nOne hour\n";
        SubtitleTrack t = SubtitleParser.parseText(v, "a.vtt");
        check(t != null && t.size() == 3, "vtt: three cues, comments and style skipped");
        check("Hello there".equals(t.textAt(1500)), "vtt: voice and class tags removed, settings ignored");
        check("First second".equals(t.textAt(4200)), "vtt: timestamp tags removed");
        check("One hour".equals(t.textAt(3600500)), "vtt: hours");
    }

    static void ass() {
        String a = "[Script Info]\nTitle: x\n\n[V4+ Styles]\nFormat: Name, Fontname\nStyle: Default,Arial\n\n[Events]\n"
                + "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Hello, world\\Nsecond{\\i1} line{\\i0}\n"
                + "Dialogue: 0,0:00:05.00,0:00:06.00,Default,,0,0,0,,{\\an8}Top\\hspace\n"
                + "Dialogue: 0,0:00:07.00,0:00:08.00,Default,,0,0,0,,{\\p1}m 0 0 l 100 0 100 100{\\p0}\n"
                + "Comment: 0,0:00:09.00,0:00:10.00,Default,,0,0,0,,not shown\n";
        SubtitleTrack t = SubtitleParser.parseText(a, "x.ass");
        check(t != null && t.size() == 2, "ass: two cues (drawing and comment skipped)");
        check("Hello, world\nsecond line".equals(t.textAt(1500)), "ass: comma in text, \\N, style codes");
        check("Top space".equals(t.textAt(5500)), "ass: \\h and position code");
        check(t.textAt(7500) == null, "ass: drawing is not shown");

        // two cues at the same time are both shown
        String two = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:01.00,0:00:05.00,D,,0,0,0,,A\nDialogue: 0,0:00:02.00,0:00:04.00,D,,0,0,0,,B\n";
        SubtitleTrack tt = SubtitleParser.parseText(two, "x.ssa");
        check("A\nB".equals(tt.textAt(3000)), "overlapping cues are joined");
        check("A".equals(tt.textAt(4500)), "overlapping: only the long one is left");
    }

    static void decoding() throws Exception {
        Charset w1256 = Charset.forName("windows-1256");
        String arabic = "مرحبا بالعالم، كيف حالك؟";
        byte[] legacy = arabic.getBytes(w1256);
        check(TextDecoding.decode(legacy, "").equals(arabic), "auto: Windows-1256 Arabic");
        check(TextDecoding.decode(legacy, "Windows-1256").equals(arabic), "forced Windows-1256");
        check(!TextDecoding.decode(legacy, "Windows-1252").equals(arabic), "forced wrong encoding gives different text");

        String urdu = "ٹھیک ہے، کیا حال ہے";
        check(TextDecoding.decode(utf8(urdu), "").equals(urdu), "auto: UTF-8 Urdu");
        check(TextDecoding.decode(utf8("\uFEFF" + urdu), "").equals(urdu), "UTF-8 with mark");
        check(TextDecoding.decode((urdu).getBytes("UTF-16LE"), "UTF-16LE").equals(urdu), "forced UTF-16LE");
        byte[] le = ("\uFEFF" + urdu).getBytes("UTF-16LE");
        check(TextDecoding.decode(le, "").equals(urdu), "UTF-16LE with mark");
        byte[] be = urdu.getBytes("UTF-16BE");
        byte[] beMark = new byte[be.length + 2];
        beMark[0] = (byte) 0xFE;
        beMark[1] = (byte) 0xFF;
        System.arraycopy(be, 0, beMark, 2, be.length);
        check(TextDecoding.decode(beMark, "").equals(urdu), "UTF-16BE with mark");
        String english = "Hello there, how are you doing today?";
        check(TextDecoding.decode(english.getBytes("UTF-16LE"), "").equals(english), "UTF-16LE English without mark");
        check(TextDecoding.decode(english.getBytes("UTF-16BE"), "").equals(english), "UTF-16BE English without mark");
        String french = "Café crème, déjà vu";
        check(TextDecoding.decode(french.getBytes("windows-1252"), "").equals(french), "auto: Windows-1252 French");
        check(TextDecoding.decode(new byte[0], "").equals(""), "empty input");
        check(TextDecoding.decode(utf8("abc"), "No-Such-Charset").equals("abc"), "unknown charset name falls back to automatic");

        // a whole file in the old Arabic code page
        String file = "1\n00:00:01,000 --> 00:00:02,000\n" + arabic + "\n\n";
        SubtitleTrack t = SubtitleParser.parse(file.getBytes(w1256), "x.srt", "");
        check(t != null && arabic.equals(t.textAt(1500)), "whole SRT file in Windows-1256");
    }

    static void lookup() {
        Random rnd = new Random(5);
        List<SubtitleCue> list = new ArrayList<SubtitleCue>();
        long t = 0;
        for (int i = 0; i < 10000; i++) {
            t += 500 + rnd.nextInt(3000);
            long dur = 300 + rnd.nextInt(2500);
            list.add(new SubtitleCue(t, t + dur, "cue" + i));
        }
        SubtitleTrack track = new SubtitleTrack(list);
        int wrong = 0;
        for (int k = 0; k < 20000; k++) {
            long ms = rnd.nextInt((int) t + 1000);
            String expected = null;
            for (SubtitleCue c : list) {
                if (c.startMs <= ms && c.endMs > ms) {
                    expected = expected == null ? c.text : expected + "\n" + c.text;
                }
            }
            String got = track.textAt(ms);
            if (expected == null ? got != null : !expected.equals(got)) wrong++;
        }
        check(wrong == 0, "textAt agrees with a plain search on 20000 random times (wrong: " + wrong + ")");
    }

    static void samples() throws Exception {
        byte[] tx3g = new byte[2 + 5 + 8];
        tx3g[1] = 5;
        System.arraycopy("Hello".getBytes("UTF-8"), 0, tx3g, 2, 5);   // styles after the text are ignored
        check("Hello".equals(SubtitleParser.textFromSample("text/3gpp-tt", tx3g, tx3g.length)), "tx3g sample");
        byte[] urduTx = utf8("ہیلو");
        byte[] tx2 = new byte[2 + urduTx.length];
        tx2[0] = (byte) (urduTx.length >> 8);
        tx2[1] = (byte) urduTx.length;
        System.arraycopy(urduTx, 0, tx2, 2, urduTx.length);
        check("ہیلو".equals(SubtitleParser.textFromSample("application/x-quicktime-tx3g", tx2, tx2.length)), "tx3g Urdu sample");
        check(SubtitleParser.textFromSample("text/3gpp-tt", new byte[]{0, 0}, 2) == null, "empty tx3g sample");
        byte[] ssa = utf8("12,0,Default,,0,0,0,,Hello, you\\Nthere");
        check("Hello, you\nthere".equals(SubtitleParser.textFromSample("text/x-ssa", ssa, ssa.length)), "ssa sample from mkv");
        byte[] srt = utf8("<b>Bold</b> text");
        check("Bold text".equals(SubtitleParser.textFromSample("application/x-subrip", srt, srt.length)), "subrip sample");
        check(SubtitleParser.textFromSample("application/x-subrip", null, 0) == null, "no data");

        long[] st = {1000, 2000, 9000, 20000};
        String[] tx = {"a", "b", "a very long subtitle text that is shown for a long time, more than seven seconds maybe, because it has a lot of words in it, so many that the limit is reached", "d"};
        SubtitleTrack tr = SubtitleTrack.fromSamples(st, tx, 4);
        check(tr.textAt(1500) != null && "a".equals(tr.textAt(1500)), "sample cue shown");
        check(tr.textAt(1999) != null && "a".equals(tr.textAt(1999)), "ends when next starts");
        check("b".equals(tr.textAt(2500)), "second sample");
        check(tr.textAt(4500) == null, "short text does not stay forever");
        check(tr.textAt(9000 + 6999) != null && tr.textAt(9000 + 7000) == null, "longest time is 7 seconds");
    }

    static void finder() throws Exception {
        File dir = File.createTempFile("subs", "dir");
        dir.delete();
        dir.mkdirs();
        String[] names = {"Movie.mkv", "Movie.srt", "movie.en.srt", "Movie.ur.ass", "Movie2.srt", "Other.srt", "Movie.txt", "Movie.vtt"};
        for (String n : names) {
            FileOutputStream fo = new FileOutputStream(new File(dir, n));
            fo.write(1);
            fo.close();
        }
        List<File> found = SubtitleFinder.find(new File(dir, "Movie.mkv"));
        StringBuilder sb = new StringBuilder();
        for (File f : found) sb.append(f.getName()).append(' ');
        check(found.size() == 4, "finder: 4 files belong to the video, got: " + sb);
        check(sb.indexOf("Movie2") < 0 && sb.indexOf("Other") < 0 && sb.indexOf("txt") < 0, "finder: others not included");
        check(SubtitleFinder.find(null).isEmpty(), "finder: null");
        check(SubtitleFinder.isSubtitleName("A.SRT") && !SubtitleFinder.isSubtitleName("a.mp4"), "finder: names");
        for (File f : dir.listFiles()) f.delete();
        dir.delete();
    }

    static void names() {
        check("Urdu".equals(LangNames.name("urd")) && "Urdu".equals(LangNames.name("ur")), "language names");
        check("English".equals(LangNames.name("eng")) && "English".equals(LangNames.name("en-US")), "english");
        check(LangNames.name("und") == null && LangNames.name("") == null && LangNames.name(null) == null, "no language");
        check("XYZ".equals(LangNames.name("xyz")), "unknown code in capitals");
    }
}
