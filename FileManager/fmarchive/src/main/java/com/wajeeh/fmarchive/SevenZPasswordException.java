package com.wajeeh.fmarchive;

import java.io.IOException;

/** A 7z archive is encrypted: the password is missing ({@link #wrong} false) or does not fit ({@link #wrong} true). */
public final class SevenZPasswordException extends IOException {
    public final boolean wrong;

    public SevenZPasswordException(boolean wrong) {
        super(wrong ? "Wrong password" : "This archive needs a password");
        this.wrong = wrong;
    }
}
