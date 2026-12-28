package com.wajeeh.fmpdf;

/** A reference to another object: "12 0 R". */
public final class PdfRef {
    public final int num;
    public final int gen;

    public PdfRef(int num, int gen) {
        this.num = num;
        this.gen = gen;
    }

    @Override public boolean equals(Object o) {
        return o instanceof PdfRef && ((PdfRef) o).num == num && ((PdfRef) o).gen == gen;
    }

    @Override public int hashCode() {
        return num * 31 + gen;
    }

    @Override public String toString() {
        return num + " " + gen + " R";
    }
}
