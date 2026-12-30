package com.wajeeh.fmpdf;

public final class PdfStream {
    public final PdfDict dict;
    final int start;
    final int length;
    final byte[] inline;
    int objNum = -1;
    int objGen = 0;

    PdfStream(PdfDict dict, int start, int length) {
        this.dict = dict;
        this.start = start;
        this.length = length;
        this.inline = null;
    }

    PdfStream(PdfDict dict, byte[] data) {
        this.dict = dict;
        this.start = 0;
        this.length = data.length;
        this.inline = data;
    }
}
