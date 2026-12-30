package com.wajeeh.fmpdf;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;

public final class PdfReader implements Closeable {
    private final PdfDocument doc;
    private final PdfTextExtractor extractor;

    private PdfReader(PdfDocument doc) {
        this.doc = doc;
        this.extractor = new PdfTextExtractor(doc);
    }

    public static PdfReader open(File file, String password) throws IOException {
        return new PdfReader(PdfDocument.open(file, password));
    }

    public static PdfReader open(byte[] data, String password) throws IOException {
        return new PdfReader(PdfDocument.open(data, password));
    }

    public boolean isEncrypted() {
        return doc.isEncrypted();
    }

    public int pageCount() {
        return doc.pageCount();
    }

    public String pageText(int index) {
        return extractor.pageText(index);
    }

    public void saveUnprotectedCopy(File out) throws IOException {
        PdfWriter.saveCopy(doc, out);
    }

    @Override public void close() throws IOException {
        doc.close();
    }
}
