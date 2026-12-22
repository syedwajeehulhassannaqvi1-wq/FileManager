package com.wajeeh.fmarchive;

/** One item inside a tar archive: a file, a folder, a link, or something special. */
public final class TarEntry {

    public static final int FILE = 0;
    public static final int DIRECTORY = 1;
    public static final int SYMLINK = 2;
    public static final int HARDLINK = 3;
    /** Devices, pipes and other special entries. They cannot be created on phone storage. */
    public static final int OTHER = 4;

    private final String name;
    private final int type;
    private final long size;
    private final long modifiedMillis;
    private final int mode;
    private final String linkName;
    private final boolean sparse;

    TarEntry(String name, int type, long size, long modifiedMillis, int mode, String linkName, boolean sparse) {
        this.name = name;
        this.type = type;
        this.size = size;
        this.modifiedMillis = modifiedMillis;
        this.mode = mode;
        this.linkName = linkName;
        this.sparse = sparse;
    }

    /** Path inside the archive, with "/" between the parts. */
    public String getName() {
        return name;
    }

    public int getType() {
        return type;
    }

    /** Number of data bytes of a file. 0 for folders and links. */
    public long getSize() {
        return size;
    }

    /** Last modified time in milliseconds since 1970, or 0 when the archive has none. */
    public long getModifiedMillis() {
        return modifiedMillis;
    }

    /** Unix permission bits, for example 0644 octal. */
    public int getMode() {
        return mode;
    }

    /** Target of a link, or null. */
    public String getLinkName() {
        return linkName;
    }

    public boolean isFile() {
        return type == FILE;
    }

    public boolean isDirectory() {
        return type == DIRECTORY;
    }

    public boolean isSymbolicLink() {
        return type == SYMLINK;
    }

    public boolean isHardLink() {
        return type == HARDLINK;
    }

    /** GNU "sparse" files (files with holes) are stored in a special way that this library does not unpack. */
    public boolean isSparse() {
        return sparse;
    }
}
