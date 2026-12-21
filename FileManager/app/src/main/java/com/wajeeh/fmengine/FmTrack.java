package com.wajeeh.fmengine;

/** One audio track or subtitle track of a file. id is what setAudioTrack / setSubtitleTrack want. */
public final class FmTrack {
    public final int id;
    public final String name;
    public final String language;   // may be null
    public final String mime;       // may be null
    public final boolean external;  // a subtitle file that was loaded next to the video or added by the user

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
