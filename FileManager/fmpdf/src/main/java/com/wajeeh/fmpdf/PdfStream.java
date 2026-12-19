package com.wajeeh.fmpdf;

/** A PDF stream: a dictionary and the bytes behind it. The bytes are still encrypted and compressed as in the file. */
public final class PdfStream {
    public final PdfDict dict;
    final int start;        // position of the data in the file
    final int length;
    final byte[] inline;    // data that is not in the file (inline images)
    int objNum = -1;        // the object this stream belongs to (needed to decrypt it)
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
