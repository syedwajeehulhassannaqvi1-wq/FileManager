package com.wajeeh.fmpdf;

/** The PDF needs a password, or the password that was given is wrong. */
public class PdfPasswordException extends PdfException {
    private static final long serialVersionUID = 1L;

    public PdfPasswordException(String message) {
        super(message);
    }
}
