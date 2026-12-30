package com.wajeeh.filemanager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

final class SectionSnapshot {
    final Map<String, List<File>> groups = new TreeMap<String, List<File>>();
    final Map<File, Long> times = new ConcurrentHashMap<File, Long>();

    private static final int VERSION = 4;

    static synchronized void write(File target, Map<String, List<File>> groups, Map<File, Long> times) {
        File tmp = new File(target.getPath() + ".tmp");
        try {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)));
            try {
                out.writeInt(VERSION);
                out.writeInt(groups.size());
                for (Map.Entry<String, List<File>> e : groups.entrySet()) {
                    out.writeUTF(e.getKey());
                    out.writeInt(e.getValue().size());
                    for (File f : e.getValue()) {
                        out.writeUTF(f.getPath());
                        Long t = times.get(f);
                        out.writeLong(t == null ? 0L : t);
                    }
                }
            } finally {
                out.close();
            }
            if (!tmp.renameTo(target)) tmp.delete();
        } catch (IOException e) {
            tmp.delete();
        }
    }

    static synchronized SectionSnapshot read(File source) {
        if (!source.isFile()) return null;
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(source)));
            try {
                if (in.readInt() != VERSION) return null;
                SectionSnapshot s = new SectionSnapshot();
                for (int g = in.readInt(); g > 0; g--) {
                    String key = in.readUTF();
                    List<File> files = new ArrayList<File>();
                    for (int n = in.readInt(); n > 0; n--) {
                        File f = new File(in.readUTF());
                        long t = in.readLong();
                        files.add(f);
                        if (t != 0L) s.times.put(f, t);
                    }
                    s.groups.put(key, files);
                }
                return s;
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }
}
