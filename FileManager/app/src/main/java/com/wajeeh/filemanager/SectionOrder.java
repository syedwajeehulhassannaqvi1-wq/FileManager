package com.wajeeh.filemanager;

import java.io.File;
import java.util.List;

final class SectionOrder {
    interface Times {
        long arrived(File f);
    }

    interface Content {
        List<File> files(File dir);
        List<File> folders(File dir);
    }

    private SectionOrder() {
    }

    static long activity(File dir, List<File> files, long movedAt, Times times, Content content) {
        return activity(dir, files, movedAt, times, content, 0);
    }

    private static long activity(File dir, List<File> files, long movedAt, Times times, Content content, int depth) {
        long newest = movedAt;
        for (File f : files) newest = Math.max(newest, times.arrived(f));
        boolean empty = files.isEmpty();
        if (dir != null && content != null && depth < 20) {
            for (File sub : content.folders(dir)) {
                empty = false;
                newest = Math.max(newest, times.arrived(sub));
                newest = Math.max(newest, activity(sub, content.files(sub), 0, times, content, depth + 1));
            }
        }
        if (empty && dir != null) newest = Math.max(newest, times.arrived(dir));
        return newest;
    }
}
