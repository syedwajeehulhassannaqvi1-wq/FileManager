package com.wajeeh.fmengine;

public final class FmTrack {
    public final int id;
    public final String name;
    public final String language;
    public final String mime;
    public final boolean external;

    public FmTrack(int id, String name, String language, String mime, boolean external) {
        this.id = id;
        this.name = name;
        this.language = language;
        this.mime = mime;
        this.external = external;
    }

    @Override
    public String toString() {
        return name;
    }
}
