package com.wajeeh.fmplayer;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Names of the languages that audio and subtitle tracks are tagged with ("urd" gives "Urdu"). */
public final class LangNames {

    private LangNames() {
    }

    private static final Map<String, String> MAP = new HashMap<String, String>();

    private static void add(String name, String... codes) {
        for (String c : codes) MAP.put(c, name);
    }

    static {
        add("English", "en", "eng");
        add("Urdu", "ur", "urd");
        add("Hindi", "hi", "hin");
        add("Arabic", "ar", "ara");
        add("Persian", "fa", "fas", "per");
        add("Punjabi", "pa", "pan");
        add("Pashto", "ps", "pus");
        add("Sindhi", "sd", "snd");
        add("Bengali", "bn", "ben");
        add("Tamil", "ta", "tam");
        add("French", "fr", "fra", "fre");
        add("German", "de", "deu", "ger");
        add("Spanish", "es", "spa");
        add("Portuguese", "pt", "por");
        add("Italian", "it", "ita");
        add("Russian", "ru", "rus");
        add("Turkish", "tr", "tur");
        add("Chinese", "zh", "zho", "chi");
        add("Japanese", "ja", "jpn");
        add("Korean", "ko", "kor");
        add("Indonesian", "id", "ind");
        add("Malay", "ms", "msa", "may");
        add("Dutch", "nl", "nld", "dut");
        add("Polish", "pl", "pol");
        add("Greek", "el", "ell", "gre");
        add("Hebrew", "he", "heb");
        add("Thai", "th", "tha");
        add("Vietnamese", "vi", "vie");
        add("Swedish", "sv", "swe");
    }

    /** Null for empty or undetermined ("und") codes. Unknown codes are returned in capital letters. */
    public static String name(String code) {
        if (code == null) return null;
        String c = code.trim().toLowerCase(Locale.ROOT);
        if (c.length() == 0 || c.equals("und") || c.equals("unk") || c.equals("zxx")) return null;
        int dash = c.indexOf('-');
        if (dash > 0) c = c.substring(0, dash);
        String n = MAP.get(c);
        return n != null ? n : c.toUpperCase(Locale.ROOT);
    }
}
