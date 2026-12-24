package com.wajeeh.filemanager;

import java.util.List;

/** The one type to tell the other app when several files are shared together. No Android classes (tested on a computer). */
final class ShareMime {

    private ShareMime() {
    }

    /** All the same: that type. Same kind (image/jpeg, image/png): "image/*". Otherwise "*" + "/*". */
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
