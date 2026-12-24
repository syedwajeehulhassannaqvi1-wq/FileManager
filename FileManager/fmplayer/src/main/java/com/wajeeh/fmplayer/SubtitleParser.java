package com.wajeeh.fmplayer;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads subtitle files: SubRip (.srt), WebVTT (.vtt) and SubStation Alpha (.ass / .ssa). */
public final class SubtitleParser {

    private SubtitleParser() {
    }

    /** Returns null when the file has no subtitles in it. forcedCharset: "" or null for automatic. */
    public static SubtitleTrack parse(byte[] data, String fileName, String forcedCharset) {
        String text = TextDecoding.decode(data, forcedCharset);
        return parseText(text, fileName);
    }

    public static SubtitleTrack parseText(String text, String fileName) {
        if (text == null) return null;
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        String head = text.length() > 2000 ? text.substring(0, 2000) : text;
        boolean ass = head.contains("[Script Info]") || head.contains("[V4+ Styles]") || head.contains("[V4 Styles]")
                || ((lower.endsWith(".ass") || lower.endsWith(".ssa")) && text.contains("Dialogue:"));
        List<SubtitleCue> cues = ass ? parseAss(text) : parseTimedBlocks(text);
        if (cues.isEmpty()) return null;
        return new SubtitleTrack(cues);
    }

    // ------------------------------------------------------------------ SRT and WebVTT

    /** SRT and WebVTT both have lines "start --> end" followed by the text lines until an empty line. */
    static List<SubtitleCue> parseTimedBlocks(String text) {
        List<SubtitleCue> out = new ArrayList<SubtitleCue>();
        String[] lines = text.split("\n", -1);
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            int arrow = line.indexOf("-->");
            if (arrow < 0) {
                i++;
                continue;
            }
            long start = parseTime(line.substring(0, arrow).trim());
            String right = line.substring(arrow + 3).trim();
            int sp = right.indexOf(' ');
            if (sp > 0) right = right.substring(0, sp);   // WebVTT cue settings follow the end time
            long end = parseTime(right);
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < lines.length) {
                String t = lines[i];
                if (t.trim().length() == 0) break;
                // a number line followed by a timing line starts the next cue (when the empty line is missing)
                if (isDigits(t.trim()) && i + 1 < lines.length && lines[i + 1].contains("-->")) break;
                if (t.contains("-->") && parseTime(t.substring(0, t.indexOf("-->")).trim()) >= 0) break;
                if (sb.length() > 0) sb.append('\n');
                sb.append(t);
                i++;
            }
            if (start < 0 || end < 0) continue;
            String clean = cleanMarkup(sb.toString());
            if (clean.length() == 0) continue;
            if (end < start) end = start + 2000;
            out.add(new SubtitleCue(start, end, clean));
        }
        return out;
    }

    private static boolean isDigits(String s) {
        if (s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    /** "01:02:03,456", "02:03.456", "1:02:03.45" ... to milliseconds, -1 when it is not a time. */
    static long parseTime(String s) {
        if (s == null) return -1;
        s = s.trim().replace(',', '.');
        if (s.length() == 0) return -1;
        String[] parts = s.split(":");
        if (parts.length < 2 || parts.length > 3) return -1;
        try {
            long h = 0, m;
            String secPart;
            if (parts.length == 3) {
                h = Long.parseLong(parts[0].trim());
                m = Long.parseLong(parts[1].trim());
                secPart = parts[2].trim();
            } else {
                m = Long.parseLong(parts[0].trim());
                secPart = parts[1].trim();
            }
            long sec, ms = 0;
            int dot = secPart.indexOf('.');
            if (dot >= 0) {
                sec = Long.parseLong(secPart.substring(0, dot));
                String frac = secPart.substring(dot + 1);
                if (frac.length() > 3) frac = frac.substring(0, 3);
                while (frac.length() < 3) frac = frac + "0";
                ms = Long.parseLong(frac);
            } else {
                sec = Long.parseLong(secPart);
            }
            if (h < 0 || m < 0 || sec < 0) return -1;
            return ((h * 60 + m) * 60 + sec) * 1000 + ms;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ ASS / SSA

    static List<SubtitleCue> parseAss(String text) {
        List<SubtitleCue> out = new ArrayList<SubtitleCue>();
        String[] lines = text.split("\n", -1);
        boolean inEvents = false;
        int iStart = 1, iEnd = 2, iText = 9, fields = 10;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (line.startsWith("[")) {
                inEvents = line.equalsIgnoreCase("[Events]");
                continue;
            }
            if (!inEvents) continue;
            if (line.regionMatches(true, 0, "Format:", 0, 7)) {
                String[] f = line.substring(7).split(",");
                fields = f.length;
                for (int k = 0; k < f.length; k++) {
                    String n = f[k].trim().toLowerCase(Locale.ROOT);
                    if (n.equals("start")) iStart = k;
                    else if (n.equals("end")) iEnd = k;
                    else if (n.equals("text")) iText = k;
                }
                continue;
            }
            if (!line.regionMatches(true, 0, "Dialogue:", 0, 9)) continue;
            String[] p = line.substring(9).trim().split(",", fields);
            if (p.length <= Math.max(iText, Math.max(iStart, iEnd))) continue;
            long s = parseTime(p[iStart]);
            long e = parseTime(p[iEnd]);
            if (s < 0 || e < 0) continue;
            String t = assText(p[iText]);
            if (t == null || t.length() == 0) continue;
            out.add(new SubtitleCue(s, e, t));
        }
        return out;
    }

    /** Text part of an ASS line: removes {\...} style codes, turns \N into a new line. Null for drawings. */
    static String assText(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder();
        boolean drawing = false;
        int n = raw.length();
        for (int i = 0; i < n; i++) {
            char c = raw.charAt(i);
            if (c == '{') {
                int close = raw.indexOf('}', i);
                if (close < 0) {
                    sb.append(c);
                    continue;
                }
                String code = raw.substring(i + 1, close);
                if (code.matches("(?s).*\\\\p[1-9].*")) drawing = true;
                if (code.matches("(?s).*\\\\p0.*")) drawing = false;
                i = close;
                continue;
            }
            if (drawing) continue;
            if (c == '\\' && i + 1 < n) {
                char d = raw.charAt(i + 1);
                if (d == 'N' || d == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                }
                if (d == 'h') {
                    sb.append(' ');
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        String r = sb.toString().trim();
        return r.length() == 0 ? null : r;
    }

    // ------------------------------------------------------------------ text from video files

    /** The text of one subtitle sample that was read out of a video file (mkv, mp4 ...). Null when empty. */
    public static String textFromSample(String mime, byte[] d, int len) {
        if (d == null || len <= 0) return null;
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        Charset utf8 = Charset.forName("UTF-8");
        if (m.contains("3gpp") || m.contains("tx3g")) {
            if (len < 2) return null;
            int textLen = ((d[0] & 0xFF) << 8) | (d[1] & 0xFF);
            textLen = Math.min(textLen, len - 2);
            if (textLen <= 0) return null;
            String r = cleanMarkup(new String(d, 2, textLen, utf8));
            return r.length() == 0 ? null : r;
        }
        String s = new String(d, 0, len, utf8);
        if (m.contains("ssa") || m.contains("ass")) {
            // Matroska keeps the line without times: ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text
            int commas = 0, i = 0;
            while (i < s.length() && commas < 8) {
                if (s.charAt(i) == ',') commas++;
                i++;
            }
            return assText(commas == 8 ? s.substring(i) : s);
        }
        String r = cleanMarkup(s);
        return r.length() == 0 ? null : r;
    }

    // ------------------------------------------------------------------ markup

    /** Removes <i> <b> <font ..> tags, {\an8} codes and WebVTT timestamps; turns &amp; and friends into letters. */
    public static String cleanMarkup(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c == '<') {
                int close = s.indexOf('>', i);
                if (close > i && close - i <= 80 && looksLikeTag(s, i + 1, close)) {
                    i = close;
                    continue;
                }
            } else if (c == '{') {
                int close = s.indexOf('}', i);
                if (close > i && i + 1 < n && s.charAt(i + 1) == '\\') {
                    i = close;
                    continue;
                }
            }
            sb.append(c);
        }
        String r = sb.toString();
        if (r.indexOf('&') >= 0) {
            r = r.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                    .replace("&#39;", "'").replace("&apos;", "'").replace("&lrm;", "\u200E").replace("&rlm;", "\u200F")
                    .replace("&amp;", "&");
        }
        String[] lines = r.split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.length() == 0) continue;
            if (out.length() > 0) out.append('\n');
            out.append(t);
        }
        return out.toString();
    }

    private static boolean looksLikeTag(String s, int from, int to) {
        if (from >= to) return false;
        char c = s.charAt(from);
        if (c == '/') from++;
        if (from >= to) return false;
        c = s.charAt(from);
        return Character.isLetter(c) || Character.isDigit(c);   // <i>, </i>, <font ...>, <c.red>, <00:01:02.000>
    }
}
