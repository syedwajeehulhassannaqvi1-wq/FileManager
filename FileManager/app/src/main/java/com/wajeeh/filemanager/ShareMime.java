package com.wajeeh.filemanager;

import java.util.List;

final class ShareMime {
    private ShareMime() {
    }

    static String common(List<String> types) {
        String first = null;
        String kind = null;
        boolean sameType = true, sameKind = true;
        for (String t : types) {
            if (t == null || t.indexOf('/') <= 0 || t.startsWith("*")) return "*/*";
            String k = t.substring(0, t.indexOf('/'));
            if (first == null) {
                first = t;
                kind = k;
            } else {
                if (!first.equals(t)) sameType = false;
                if (!kind.equals(k)) sameKind = false;
            }
        }
        if (first == null) return "*/*";
        if (sameType) return first;
        return sameKind ? kind + "/*" : "*/*";
    }
}
