package com.wajeeh.fmpdf;

import java.util.LinkedHashMap;

/** A PDF dictionary: names (without the slash) to values. Values can be references; PdfDocument resolves them. */
public final class PdfDict extends LinkedHashMap<String, Object> {
    private static final long serialVersionUID = 1L;
}
