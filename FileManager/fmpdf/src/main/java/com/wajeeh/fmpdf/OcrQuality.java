package com.wajeeh.fmpdf;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Estimates whether the text of one page can really be read, and in which language it is.
 * It is an automatic estimate (word list and letter checks), not a comparison with the printed page.
 */
public final class OcrQuality {

    public enum Status {
        READABLE("Successful and Readable"),
        PARTIAL("Partially Readable"),
        UNREADABLE("Unreadable Text"),
        FAILED("OCR Failed"),
        EMPTY("Empty Page");

        public final String label;

        Status(String label) { this.label = label; }
    }

    public static final class Result {
        public final Status status;
        public final String reason, language;

        Result(Status status, String reason, String language) {
            this.status = status;
            this.reason = reason;
            this.language = language;
        }
    }

    private static final Set<String> URDU =
            new HashSet<String>(Arrays.asList(UrduWords.LIST.trim().split("\\s+")));
    private static final String URDU_ONLY = "ٹڈڑںھہۃےۓیکگپچژ";

    private OcrQuality() { }

    /**
     * text: what was read. failure: why reading failed, or null. ink: share of dark dots on the page
     * picture (0 to 1), or -1 if no picture was made. ocr: true if the text came from OCR.
     */
    public static Result check(String text, String failure, double ink, boolean ocr) {
        String t = text == null ? "" : text.trim();
        if (t.length() == 0) {
            if (failure != null) return new Result(Status.FAILED, failure, "Unknown");
            if (ink >= 0 && ink < 0.002) return new Result(Status.EMPTY, "The page picture is blank", "None");
            return new Result(Status.FAILED, ink < 0 ? "No text was found and no page picture could be checked"
                    : "The page has ink (" + percent(ink) + " of the page) but no letter was recognised", "Unknown");
        }
        int arabic = 0, urduOnly = 0, latin = 0, other = 0, bad = 0, all = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isWhitespace(c)) continue;
            all++;
            if (c == '\uFFFD' || (c >= '\uE000' && c <= '\uF8FF') || Character.isISOControl(c)) bad++;
            else if (Character.isLetter(c)) {
                Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
                if (b == Character.UnicodeBlock.ARABIC || b == Character.UnicodeBlock.ARABIC_SUPPLEMENT
                        || b == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A
                        || b == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B) {
                    arabic++;
                    if (URDU_ONLY.indexOf(c) >= 0) urduOnly++;
                } else if (b == Character.UnicodeBlock.BASIC_LATIN || b == Character.UnicodeBlock.LATIN_1_SUPPLEMENT
                        || b == Character.UnicodeBlock.LATIN_EXTENDED_A) {
                    latin++;
                } else {
                    other++;
                }
            }
        }
        int letters = arabic + latin + other;
        String language;
        if (letters == 0) language = "Numbers or symbols only";
        else if (arabic >= letters * 0.5) language = urduOnly > arabic * 0.05 ? "Urdu" : "Arabic script (Urdu or Arabic)";
        else if (latin >= letters * 0.5) language = "English / Latin script";
        else language = "Other script";
        if (letters > 0 && arabic > letters * 0.2 && latin > letters * 0.2) language = "Mixed Urdu/Arabic and English";

        double badShare = all == 0 ? 0 : (double) bad / all;
        if (badShare > 0.2) {
            return new Result(Status.UNREADABLE, percent(badShare) + " of the characters are broken symbols", language);
        }
        String[] words = t.split("[\\s\\p{Punct}۔،؟؛‘’“”]+");
        int count = 0, good = 0, single = 0;
        boolean urdu = letters > 0 && arabic >= letters * 0.5;
        boolean english = letters > 0 && latin >= letters * 0.5;
        for (String w : words) {
            if (w.length() == 0 || w.matches("[\\p{Nd}]+")) continue;
            count++;
            if (urdu) {
                if (URDU.contains(w)) good++;
                if (w.length() == 1 && !w.equals("و") && !w.equals("آ")) single++;
            } else if (english) {
                if (looksEnglish(w)) good++;
            }
        }
        if (count < 3) {
            return new Result(Status.PARTIAL, "Very little text (" + t.length()
                    + " characters), so it cannot be judged; please check this page", language);
        }
        if (!urdu && !english) {
            return new Result(badShare > 0.02 ? Status.PARTIAL : Status.READABLE,
                    "No word check exists for this script; only broken symbols were checked", language);
        }
        double share = (double) good / count, singles = (double) single / count;
        String measure = urdu
                ? percent(share) + " of " + count + " words are known common Urdu words, "
                        + percent(singles) + " are single loose letters"
                : percent(share) + " of " + count + " words look like real words";
        Status s;
        if (urdu) {
            if (share >= 0.40 && singles < 0.2) s = Status.READABLE;
            else if (share >= 0.15 && singles < 0.4) s = Status.PARTIAL;
            else s = Status.UNREADABLE;
        } else {
            s = share >= 0.8 ? Status.READABLE : share >= 0.5 ? Status.PARTIAL : Status.UNREADABLE;
        }
        if (s == Status.READABLE && badShare > 0.02) s = Status.PARTIAL;
        if (s == Status.READABLE && ocr && ink > 0.02 && t.length() < 40) {
            s = Status.PARTIAL;
            measure += "; the page has much ink but little text, so it is probably incomplete";
        }
        if (s == Status.UNREADABLE) measure = "Text was extracted but it is wrong or not readable: " + measure;
        else if (s == Status.PARTIAL) measure = "Parts are wrong or missing: " + measure;
        return new Result(s, measure, language);
    }

    private static boolean looksEnglish(String w) {
        if (!w.matches("[A-Za-z]+")) return false;
        if (w.length() == 1) return "aAI".indexOf(w.charAt(0)) >= 0;
        String low = w.toLowerCase(Locale.US);
        boolean caps = w.equals(w.toUpperCase(Locale.US));
        if (!caps && !w.substring(1).equals(low.substring(1))) return false;   // lOokS likE thiS
        return (caps || low.matches(".*[aeiouy].*")) && !low.matches(".*[^aeiouy]{6,}.*");
    }

    static String percent(double share) {
        return Math.round(share * 100) + "%";
    }
}
