package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.media.ExifInterface;
import android.net.Uri;
import android.widget.Toast;
import java.io.File;
import java.util.*;

/**
 * Favourite, stars and tags of photos, kept only inside this app; the photo file is not changed.
 * A photo is known by its size and time, so the marks stay after a rename or a move.
 */
final class PhotoMarks {

    private static final class Mark {
        String path = "", tags = "", folders = "";   // folders: names with a tab between
        boolean fav;
        int stars;
    }

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("photo_marks", Context.MODE_PRIVATE);
    }

    private static String key(File f) {
        return f.length() + ":" + f.lastModified();
    }

    private static Mark parse(String s) {
        Mark m = new Mark();
        if (s == null) return m;
        String[] p = s.split("\n", -1);
        if (p.length < 4) return m;
        m.path = p[0];
        m.fav = p[1].equals("1");
        m.stars = Integer.parseInt(p[2]);
        m.tags = p[3];
        if (p.length > 4) m.folders = p[4];
        return m;
    }

    private static void save(Context c, File f, Mark m) {
        SharedPreferences.Editor e = store(c).edit();
        if (!m.fav && m.stars == 0 && m.tags.length() == 0 && m.folders.length() == 0) e.remove(key(f));
        else e.putString(key(f), f.getAbsolutePath() + "\n" + (m.fav ? "1" : "0") + "\n" + m.stars + "\n" + m.tags + "\n" + m.folders);
        e.apply();
    }

    /** A file or a whole folder was renamed or moved: its marks follow it. */
    static void moved(Context c, File from, File to) {
        String old = from.getAbsolutePath();
        SharedPreferences.Editor e = store(c).edit();
        for (Map.Entry<String, ?> x : store(c).getAll().entrySet()) {
            String v = (String) x.getValue();
            Mark m = parse(v);
            if (!m.path.equals(old) && !m.path.startsWith(old + "/")) continue;
            String path = to.getAbsolutePath() + m.path.substring(old.length());
            File now = new File(path);
            e.remove(x.getKey());
            e.putString(now.isFile() ? key(now) : x.getKey(), path + v.substring(m.path.length()));
        }
        e.apply();
    }

    static String id(File f) {
        return key(f);
    }

    /** The photo was edited and saved over itself: keep its marks. */
    static void replaced(Context c, String oldId, File now) {
        String v = store(c).getString(oldId, null);
        if (v != null) store(c).edit().remove(oldId).putString(key(now), v).apply();
    }

    static void open(final Activity a, final File f) {
        final Mark m = parse(store(a).getString(key(f), null));
        if (m.fav || m.stars > 0 || m.tags.length() > 0 || m.folders.length() > 0) save(a, f, m);   // remembers where the photo is now
        String[] items = {
                m.fav ? "Remove from favourites" : "Add to favourites",
                "Rating, now " + m.stars + " of 5 stars",
                "Tags: " + (m.tags.length() == 0 ? "none" : m.tags),
                "Show favourite, rated and tagged photos",
                "Show where it was taken, on a map",
                "Put in a favourite folder",
                "Open favourite folders"};
        new AlertDialog.Builder(a).setTitle("Favourite, rating, tags, map")
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            m.fav = !m.fav;
                            save(a, f, m);
                            toast(a, m.fav ? "Added to favourites" : "Removed from favourites");
                        } else if (w == 1) rate(a, f, m);
                        else if (w == 2) tags(a, f, m);
                        else if (w == 3) find(a);
                        else if (w == 4) map(a, f);
                        else if (w == 5) folders(a, f);
                        else folders(a, null);
                    }
                })).setNegativeButton("Close", null).show();
    }

    private static void rate(final Activity a, final File f, final Mark m) {
        String[] s = {"No rating", "1 star", "2 stars", "3 stars", "4 stars", "5 stars"};
        new AlertDialog.Builder(a).setTitle("Rating")
                .setSingleChoiceItems(s, m.stars, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        m.stars = w;
                        save(a, f, m);
                        d.dismiss();
                    }
                })).setNegativeButton("Close", null).show();
    }

    private static void tags(final Activity a, final File f, final Mark m) {
        FileOps.prompt(a, "Tags, with a comma between them", "For example family, trip", m.tags, false,
                new FileOps.Input() {
                    @Override public void ok(String s) {
                        m.tags = s.replace('\n', ' ').trim();
                        save(a, f, m);
                        toast(a, "Tags saved");
                    }
                }, null);
    }

    private static void find(final Activity a) {
        FileOps.prompt(a, "Which photos?", "Empty for all, or a tag, or 1 to 5 stars, or favourite", "", false,
                new FileOps.Input() {
                    @Override public void ok(String s) {
                        list(a, s.trim().toLowerCase(Locale.ROOT));
                    }
                }, null);
    }

    private static void list(final Activity a, String want) {
        final List<File> found = new ArrayList<File>();
        for (Object value : store(a).getAll().values()) {
            Mark m = parse((String) value);
            boolean match = want.length() == 0 || (want.equals("favourite") && m.fav)
                    || (want.matches("[1-5]") && m.stars == Integer.parseInt(want))
                    || m.tags.toLowerCase(Locale.ROOT).contains(want);
            File f = new File(m.path);
            if (match && f.isFile()) found.add(f);
        }
        if (found.isEmpty()) {
            toast(a, "No marked photos found");
            return;
        }
        Collections.sort(found);
        String[] names = new String[found.size()];
        for (int i = 0; i < names.length; i++) names[i] = found.get(i).getName();
        new AlertDialog.Builder(a).setTitle(names.length + " photos")
                .setItems(names, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        a.startActivity(new Intent(a, PictureViewerActivity.class)
                                .putExtra("path", found.get(w).getAbsolutePath()));
                    }
                })).setNegativeButton("Close", null).show();
    }

    private static SharedPreferences names(Context c) {
        return c.getSharedPreferences("photo_folders", Context.MODE_PRIVATE);
    }

    /** With a photo: choose the folder to put it in. Without: choose a folder to look into. */
    private static void folders(final Activity a, final File f) {
        final List<String> all = new ArrayList<String>(names(a).getAll().keySet());
        Collections.sort(all, String.CASE_INSENSITIVE_ORDER);
        final List<String> shown = new ArrayList<String>(all);
        shown.add("New folder");
        new AlertDialog.Builder(a).setTitle(f == null ? "Favourite folders" : "Put in which folder?")
                .setItems(shown.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (w < all.size()) {
                            if (f == null) inside(a, all.get(w));
                            else put(a, f, all.get(w));
                            return;
                        }
                        FileOps.prompt(a, "New favourite folder", "Folder name", "", false, new FileOps.Input() {
                            @Override public void ok(String s) {
                                String n = s.replace('\t', ' ').replace('\n', ' ').trim();
                                if (n.length() == 0) return;
                                names(a).edit().putBoolean(n, true).apply();
                                if (f == null) folders(a, null);
                                else put(a, f, n);
                            }
                        }, null);
                    }
                })).setNegativeButton("Close", null).show();
    }

    private static boolean has(Mark m, String folder) {
        return Arrays.asList(m.folders.split("\t")).contains(folder);
    }

    private static void put(Activity a, File f, String folder) {
        Mark m = parse(store(a).getString(key(f), null));
        if (!has(m, folder)) m.folders = m.folders.length() == 0 ? folder : m.folders + "\t" + folder;
        m.fav = true;
        save(a, f, m);
        toast(a, "Added to " + folder);
    }

    private static void take(Activity a, File f, String folder) {
        Mark m = parse(store(a).getString(key(f), null));
        List<String> left = new ArrayList<String>(Arrays.asList(m.folders.split("\t")));
        left.remove(folder);
        m.folders = android.text.TextUtils.join("\t", left);
        save(a, f, m);
    }

    private static void inside(final Activity a, final String folder) {
        final List<File> found = new ArrayList<File>();
        for (Object v : store(a).getAll().values()) {
            Mark m = parse((String) v);
            if (has(m, folder) && new File(m.path).isFile()) found.add(new File(m.path));
        }
        Collections.sort(found);
        String[] items = new String[found.size()];
        for (int i = 0; i < items.length; i++) items[i] = found.get(i).getName();
        new AlertDialog.Builder(a).setTitle(folder + ", " + items.length + " photos")
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        final File f = found.get(w);
                        new AlertDialog.Builder(a).setTitle(f.getName())
                                .setItems(new String[]{"Open", "Remove from this folder"},
                                        Tap.w(new DialogInterface.OnClickListener() {
                                            @Override public void onClick(DialogInterface x, int c) {
                                                if (c == 1) take(a, f, folder);
                                                else a.startActivity(new Intent(a, PictureViewerActivity.class)
                                                        .putExtra("path", f.getAbsolutePath()));
                                            }
                                        })).show();
                    }
                }))
                .setNeutralButton("Delete this folder", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        SharedPreferences.Editor e = store(a).edit();
                        for (Map.Entry<String, ?> x : store(a).getAll().entrySet()) {
                            Mark m = parse((String) x.getValue());
                            if (!has(m, folder)) continue;
                            List<String> left = new ArrayList<String>(Arrays.asList(m.folders.split("\t")));
                            left.remove(folder);
                            String v = (String) x.getValue();   // the folders are the last line
                            e.putString(x.getKey(), v.substring(0, v.lastIndexOf('\n') + 1)
                                    + android.text.TextUtils.join("\t", left));
                        }
                        e.apply();
                        names(a).edit().remove(folder).apply();
                        toast(a, "Folder removed. The photos are not deleted");
                    }
                }))
                .setNegativeButton("Close", null).show();
    }

    /** Favourite photos that still exist (for the widget and the screen saver). */
    static List<File> favourites(Context c) {
        List<File> list = new ArrayList<File>();
        for (Object v : store(c).getAll().values()) {
            Mark m = parse((String) v);
            if (m.fav && new File(m.path).isFile()) list.add(new File(m.path));
        }
        return list;
    }

    private static void map(Activity a, File f) {
        try {
            float[] at = new float[2];
            if (!new ExifInterface(f.getAbsolutePath()).getLatLong(at)) {
                toast(a, "This photo has no location");
                return;
            }
            String spot = at[0] + "," + at[1];
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + spot + "?q=" + spot)));
        } catch (Exception e) {
            Logger.log("show on map failed", e);
            toast(a, "No map app could show this place");
        }
    }

    private static void toast(Context c, String s) {
        DetailLog.toast(DetailLog.IMAGE, c, s, Toast.LENGTH_LONG).show();
    }
}
