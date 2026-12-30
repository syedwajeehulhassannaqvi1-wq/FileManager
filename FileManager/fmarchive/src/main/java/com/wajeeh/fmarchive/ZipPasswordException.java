package com.wajeeh.fmarchive;

import java.io.IOException;

public final class ZipPasswordException extends IOException {
    public final boolean wrong;

    public ZipPasswordException(boolean wrong) {
        super(wrong ? "Wrong password" : "This zip needs a password");
        this.wrong = wrong;
    }
}
