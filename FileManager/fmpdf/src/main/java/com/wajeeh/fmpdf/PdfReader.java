package com.wajeeh.fmpdf;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;

/**
 * The simple way to use the library: open a PDF (with a password if it has one), get the number of pages and the text
 * of every page, or save a copy without the password protection.
 */
public final class PdfReader implements Closeable {

    private final PdfDocument doc;
    private final PdfTextExtractor extractor;

    private PdfReader(PdfDocument doc) {
        this.doc = doc;
        this.extractor = new PdfTextExtractor(doc);
    }

    /**
     * password "" for a file without one. Throws PdfPasswordException when the file needs a password
     * (or the given one is wrong) and PdfException when the file cannot be read.
     */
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

    /** The text of page index (0 is the first). Empty for pages that are only pictures. */
    public String pageText(int index) {
        return extractor.pageText(index);
    }

    /** Writes a copy of the PDF that opens without a password. */
    public void saveUnprotectedCopy(File out) throws IOException {
        PdfWriter.saveCopy(doc, out);
    }

    @Override public void close() throws IOException {
        doc.close();
    }
}
