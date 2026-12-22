package com.wajeeh.fmarchive;

import java.io.IOException;

/** A zip entry is encrypted: the password is missing ({@link #wrong} false) or does not fit ({@link #wrong} true). */
public final class ZipPasswordException extends IOException {
    public final boolean wrong;

    public ZipPasswordException(boolean wrong) {
        super(wrong ? "Wrong password" : "This zip needs a password");
        this.wrong = wrong;
    }
}
