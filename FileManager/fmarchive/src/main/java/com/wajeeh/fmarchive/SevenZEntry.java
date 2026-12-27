package com.wajeeh.fmarchive;

/** One file or folder inside a 7z archive. */
public final class SevenZEntry {
    String name = "";
    boolean directory;
    boolean hasStream;
    long size;
    boolean hasMtime;
    long mtime;          // milliseconds since 1970
    boolean hasCrc;
    int crc;
    boolean hasAttributes;
    int attributes;
    int folder = -1;

    public String getName() {
        return name;
    }

    public boolean isDirectory() {
        return directory;
    }

    public boolean hasStream() {
        return hasStream;
    }

    public long getSize() {
        return size;
    }

    public boolean hasLastModified() {
        return hasMtime;
    }

    /** Milliseconds since 1970 (only valid when hasLastModified()). */
    public long getLastModified() {
        return mtime;
    }
}
