package com.wajeeh.fmpdf;

import java.util.HashMap;
import java.util.Map;

/** Names of letters in fonts ("eacute", "fi", "uni0627") to Unicode text, and the standard PDF encodings. */
final class GlyphList {

    private GlyphList() {
    }

    private static final Map<String, String> MAP = new HashMap<String, String>();

    private static void add(String name, String text) {
        MAP.put(name, text);
    }

    static {
        String[] ascii = {"space", "exclam", "quotedbl", "numbersign", "dollar", "percent", "ampersand", "quotesingle",
                "parenleft", "parenright", "asterisk", "plus", "comma", "hyphen", "period", "slash",
                "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
                "colon", "semicolon", "less", "equal", "greater", "question", "at"};
        for (int i = 0; i < ascii.length; i++) add(ascii[i], String.valueOf((char) (32 + i)));
        for (char c = 'A'; c <= 'Z'; c++) add(String.valueOf(c), String.valueOf(c));
        String[] mid = {"bracketleft", "backslash", "bracketright", "asciicircum", "underscore", "grave"};
        for (int i = 0; i < mid.length; i++) add(mid[i], String.valueOf((char) (91 + i)));
        for (char c = 'a'; c <= 'z'; c++) add(String.valueOf(c), String.valueOf(c));
        add("braceleft", "{");
        add("bar", "|");
        add("braceright", "}");
        add("asciitilde", "~");
        // Symbols of the Latin-1 block (160..191, 215, 247) are written by hand; letters are made by addLatinLetters().
        String[] latin1Symbols = {"nbspace", "exclamdown", "cent", "sterling", "currency", "yen", "brokenbar", "section",
                "dieresis", "copyright", "ordfeminine", "guillemotleft", "logicalnot", "sfthyphen", "registered", "macron",
                "degree", "plusminus", "twosuperior", "threesuperior", "acute", "mu", "paragraph", "periodcentered",
                "cedilla", "onesuperior", "ordmasculine", "guillemotright", "onequarter", "onehalf", "threequarters",
                "questiondown"};
        for (int i = 0; i < latin1Symbols.length; i++) add(latin1Symbols[i], String.valueOf((char) (160 + i)));
        add("multiply", "\u00D7");
        add("divide", "\u00F7");
        add("AE", "\u00C6");
        add("ae", "\u00E6");
        add("Eth", "\u00D0");
        add("eth", "\u00F0");
        add("Thorn", "\u00DE");
        add("thorn", "\u00FE");
        add("germandbls", "\u00DF");
        addLatinLetters();
        add("nonbreakingspace", "\u00A0");
        add("hyphenminus", "-");
        add("quoteleft", "\u2018");
        add("quoteright", "\u2019");
        add("quotedblleft", "\u201C");
        add("quotedblright", "\u201D");
        add("quotesinglbase", "\u201A");
        add("quotedblbase", "\u201E");
        add("endash", "\u2013");
        add("emdash", "\u2014");
        add("bullet", "\u2022");
        add("ellipsis", "\u2026");
        add("dagger", "\u2020");
        add("daggerdbl", "\u2021");
        add("perthousand", "\u2030");
        add("guilsinglleft", "\u2039");
        add("guilsinglright", "\u203A");
        add("fi", "fi");
        add("fl", "fl");
        add("ff", "ff");
        add("ffi", "ffi");
        add("ffl", "ffl");
        add("trademark", "\u2122");
        add("Euro", "\u20AC");
        add("florin", "\u0192");
        add("circumflex", "\u02C6");
        add("tilde", "\u02DC");
        add("OE", "\u0152");
        add("oe", "\u0153");
        add("dotlessi", "\u0131");
        add("Lslash", "\u0141");
        add("lslash", "\u0142");
        add("fraction", "\u2044");
        add("minus", "\u2212");
        add("breve", "\u02D8");
        add("caron", "\u02C7");
        add("dotaccent", "\u02D9");
        add("hungarumlaut", "\u02DD");
        add("ogonek", "\u02DB");
        add("ring", "\u02DA");
        add("Delta", "\u2206");
        add("Omega", "\u2126");
        add("pi", "\u03C0");
        add("summation", "\u2211");
        add("radical", "\u221A");
        add("infinity", "\u221E");
        add("notequal", "\u2260");
        add("lessequal", "\u2264");
        add("greaterequal", "\u2265");
        add("approxequal", "\u2248");
        add("partialdiff", "\u2202");
        add("lozenge", "\u25CA");
        add("arrowright", "\u2192");
        add("arrowleft", "\u2190");
        add("arrowup", "\u2191");
        add("arrowdown", "\u2193");
        add("checkmark", "\u2713");
        // Greek letters (names used by symbol fonts)
        String[] greek = {"alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta", "iota", "kappa", "lambda",
                "mu1", "nu", "xi", "omicron", "pi1", "rho", "sigma1", "sigma", "tau", "upsilon", "phi", "chi", "psi", "omega"};
        for (int i = 0; i < greek.length; i++) {
            if (greek[i].endsWith("1")) continue;
            int cp = 0x3B1 + i;
            if (greek[i].equals("sigma")) cp = 0x3C3;
            add(greek[i], String.valueOf((char) cp));
        }
    }

    /**
     * Makes the names of accented Latin letters from the Unicode letter names: "LATIN SMALL LETTER E WITH ACUTE"
     * gives "eacute", "LATIN CAPITAL LETTER C WITH CARON" gives "Ccaron". Covers Latin-1 and Latin Extended-A.
     */
    private static void addLatinLetters() {
        String[][] accents = {{"GRAVE", "grave"}, {"ACUTE", "acute"}, {"CIRCUMFLEX", "circumflex"}, {"TILDE", "tilde"},
                {"DIAERESIS", "dieresis"}, {"RING ABOVE", "ring"}, {"CEDILLA", "cedilla"}, {"CARON", "caron"},
                {"OGONEK", "ogonek"}, {"DOT ABOVE", "dotaccent"}, {"BREVE", "breve"}, {"MACRON", "macron"},
                {"DOUBLE ACUTE", "hungarumlaut"}};
        for (int cp = 0xC0; cp <= 0x17F; cp++) {
            String uname = Character.getName(cp);
            if (uname == null || !uname.startsWith("LATIN ")) continue;
            boolean capital = uname.startsWith("LATIN CAPITAL LETTER ");
            if (!capital && !uname.startsWith("LATIN SMALL LETTER ")) continue;
            String rest = uname.substring(capital ? 21 : 19);
            int w = rest.indexOf(" WITH ");
            if (w != 1) continue;                           // only one base letter plus a mark
            String mark = rest.substring(w + 6);
            String letter = String.valueOf(capital ? rest.charAt(0) : Character.toLowerCase(rest.charAt(0)));
            String markName = null;
            if (mark.equals("STROKE")) {
                if (rest.charAt(0) == 'L' || rest.charAt(0) == 'O') markName = "slash";
            } else {
                for (String[] a : accents) if (a[0].equals(mark)) markName = a[1];
            }
            if (markName != null) add(letter + markName, String.valueOf((char) cp));
        }
    }

    /** Unicode text of a glyph name, or null when the name is not known. */
    static String unicode(String name) {
        if (name == null) return null;
        String s = MAP.get(name);
        if (s != null) return s;
        int dot = name.indexOf('.');
        if (dot > 0) return unicode(name.substring(0, dot));   // "a.sc", "A.swash": the plain letter
        if (name.indexOf('_') > 0) {                           // "f_i": ligature made of several letters
            StringBuilder sb = new StringBuilder();
            for (String part : name.split("_")) {
                String u = unicode(part);
                if (u == null) return null;
                sb.append(u);
            }
            return sb.toString();
        }
        try {
            if (name.startsWith("uni") && name.length() >= 7 && (name.length() - 3) % 4 == 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 3; i + 4 <= name.length(); i += 4) sb.append((char) Integer.parseInt(name.substring(i, i + 4), 16));
                return sb.toString();
            }
            if (name.startsWith("u") && name.length() >= 5 && name.length() <= 7) {
                return new String(Character.toChars(Integer.parseInt(name.substring(1), 16)));
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    // ------------------------------------------------------------------ encodings (code to Unicode text)

    static String[] winAnsi() {
        String[] t = new String[256];
        String hi = "\u20AC\u2022\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u2022\u017D\u2022"
                + "\u2022\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u2022\u017E\u0178";
        for (int c = 32; c < 127; c++) t[c] = String.valueOf((char) c);
        for (int c = 128; c < 160; c++) t[c] = String.valueOf(hi.charAt(c - 128));
        for (int c = 160; c < 256; c++) t[c] = String.valueOf((char) c);
        t[127] = "\u2022";
        t[173] = "-";
        return t;
    }

    static String[] macRoman() {
        String[] t = new String[256];
        for (int c = 32; c < 127; c++) t[c] = String.valueOf((char) c);
        String hi = "\u00C4\u00C5\u00C7\u00C9\u00D1\u00D6\u00DC\u00E1\u00E0\u00E2\u00E4\u00E3\u00E5\u00E7\u00E9\u00E8"
                + "\u00EA\u00EB\u00ED\u00EC\u00EE\u00EF\u00F1\u00F3\u00F2\u00F4\u00F6\u00F5\u00FA\u00F9\u00FB\u00FC"
                + "\u2020\u00B0\u00A2\u00A3\u00A7\u2022\u00B6\u00DF\u00AE\u00A9\u2122\u00B4\u00A8\u2260\u00C6\u00D8"
                + "\u221E\u00B1\u2264\u2265\u00A5\u00B5\u2202\u2211\u220F\u03C0\u222B\u00AA\u00BA\u03A9\u00E6\u00F8"
                + "\u00BF\u00A1\u00AC\u221A\u0192\u2248\u2206\u00AB\u00BB\u2026\u00A0\u00C0\u00C3\u00D5\u0152\u0153"
                + "\u2013\u2014\u201C\u201D\u2018\u2019\u00F7\u25CA\u00FF\u0178\u2044\u00A4\u2039\u203A\uFB01\uFB02"
                + "\u2021\u00B7\u201A\u201E\u2030\u00C2\u00CA\u00C1\u00CB\u00C8\u00CD\u00CE\u00CF\u00CC\u00D3\u00D4"
                + "\uF8FF\u00D2\u00DA\u00DB\u00D9\u0131\u02C6\u02DC\u00AF\u02D8\u02D9\u02DA\u00B8\u02DD\u02DB\u02C7";
        for (int c = 128; c < 256; c++) {
            char ch = hi.charAt(c - 128);
            t[c] = ch == '\uFB01' ? "fi" : (ch == '\uFB02' ? "fl" : String.valueOf(ch));
        }
        return t;
    }

    static String[] standard() {
        String[] t = new String[256];
        for (int c = 32; c < 127; c++) t[c] = String.valueOf((char) c);
        t[0x27] = "\u2019";
        t[0x60] = "\u2018";
        int[] codes = {0xA1, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xAB, 0xAC, 0xAD, 0xAE, 0xAF, 0xB1, 0xB2, 0xB3,
                0xB4, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xBB, 0xBC, 0xBD, 0xBF, 0xC1, 0xC2, 0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC8,
                0xCA, 0xCB, 0xCD, 0xCE, 0xCF, 0xD0, 0xE1, 0xE3, 0xE8, 0xE9, 0xEA, 0xEB, 0xF1, 0xF5, 0xF8, 0xF9, 0xFA, 0xFB};
        String[] names = {"exclamdown", "cent", "sterling", "fraction", "yen", "florin", "section", "currency", "quotesingle",
                "quotedblleft", "guillemotleft", "guilsinglleft", "guilsinglright", "fi", "fl", "endash", "dagger", "daggerdbl",
                "periodcentered", "paragraph", "bullet", "quotesinglbase", "quotedblbase", "quotedblright", "guillemotright",
                "ellipsis", "perthousand", "questiondown", "grave", "acute", "circumflex", "tilde", "macron", "breve",
                "dotaccent", "dieresis", "ring", "cedilla", "hungarumlaut", "ogonek", "caron", "emdash", "AE", "ordfeminine",
                "Lslash", "Oslash", "OE", "ordmasculine", "ae", "dotlessi", "lslash", "oslash", "oe", "germandbls"};
        for (int i = 0; i < codes.length; i++) t[codes[i]] = unicode(names[i]);
        return t;
    }

    static String[] latin1() {
        String[] t = new String[256];
        for (int c = 32; c < 256; c++) t[c] = String.valueOf((char) c);
        return t;
    }
}
