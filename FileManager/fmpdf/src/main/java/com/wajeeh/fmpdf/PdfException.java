package com.wajeeh.fmpdf;

import java.io.IOException;

/** The PDF file is damaged or uses something that this library cannot read. */
public class PdfException extends IOException {
    private static final long serialVersionUID = 1L;

    public PdfException(String message) {
        super(message);
    }
}
