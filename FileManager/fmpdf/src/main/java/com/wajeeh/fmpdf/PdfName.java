package com.wajeeh.fmpdf;

/** A PDF name like /Type. The text does not contain the slash. */
public final class PdfName {
    public final String value;

    public PdfName(String value) {
        this.value = value;
    }

    @Override public boolean equals(Object o) {
        return o instanceof PdfName && ((PdfName) o).value.equals(value);
    }

    @Override public int hashCode() {
        return value.hashCode();
    }

    @Override public String toString() {
        return "/" + value;
    }
}
