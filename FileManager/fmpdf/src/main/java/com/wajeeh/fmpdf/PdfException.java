package com.wajeeh.fmpdf;

import java.io.IOException;

public class PdfException extends IOException {
    private static final long serialVersionUID = 1L;

    public PdfException(String message) {
        super(message);
    }
}
