package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.media.MediaScannerConnection;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The "More" menu for a file or folder: Open, Edit, Share, Rename / change extension, Zip, Extract, Trash. */
public class ItemActions {

    public static void showMore(final Activity a, final File f, final Runnable refresh) {
        final List<String> labels = new ArrayList<String>();
        final boolean isDir = f.isDirectory();
        final boolean inTrash = Util.isInTrash(f);
        final boolean archive = ArchiveUtil.isArchive(f);
        if (!isDir) {
            labels.add("Open");
            labels.add("Open with another app");
            if (!inTrash && Util.canEdit(f)) labels.add("Edit text (inside File Manager)");
            labels.add("Share");
        }
        if (!inTrash) {
            labels.add("Copy");
            labels.add("Cut (move)");
            labels.add(isDir ? "Rename folder" : "Rename / change extension");
            labels.add("Create ZIP File");
            labels.add("Other archive formats (7z, tar ...)");
        }
        if (archive) labels.add("Extract");
        labels.add("Copy path");
        labels.add("Properties");
        labels.add(inTrash ? "Delete permanently" : "Delete (move to Trash)");

        new AlertDialog.Builder(a)
                .setTitle(f.getName())
                .setItems(labels.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String l = labels.get(which);
                        DetailLog.add(DetailLog.FILES, "Chosen: " + l + " for " + f.getAbsolutePath());
                        if (l.equals("Open")) {
                            Util.openFile(a, f);
                        } else if (l.equals("Open with another app")) {
                            Util.openExternal(a, f);
                        } else if (l.startsWith("Edit text")) {
                            Util.openEditor(a, f);
                        } else if (l.equals("Share")) {
                            Util.share(a, f);
                        } else if (l.equals("Copy")) {
                            FileOps.setClip(a, f, false);
                        } else if (l.startsWith("Cut")) {
                            FileOps.setClip(a, f, true);
                        } else if (l.startsWith("Rename")) {
                            showRename(a, f, refresh);
                        } else if (l.equals("Create ZIP File")) {
                            java.util.List<File> one = new java.util.ArrayList<File>();
                            one.add(f);
                            FileOps.compressMany(a, one, f.getParentFile(), refresh);
                        } else if (l.startsWith("Other archive formats")) {
                            FileOps.compress(a, f, refresh);
                        } else if (l.equals("Extract")) {
                            FileOps.archiveChoice(a, f, f.getParentFile(), new FileOps.ExtractDone() {
                                @Override public void done(File outDir) {
                                    if (refresh != null) refresh.run();
                                }
                            });
                        } else if (l.equals("Copy path")) {
                            FileOps.copyPath(a, f);
                        } else if (l.equals("Properties")) {
                            FileOps.properties(a, f);
                        } else {
                            confirmDelete(a, f, inTrash, refresh);
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------ rename / change extension

    private static final String BAD_NAME_MSG = "Please type a valid name. A name cannot be empty and cannot contain a slash.";

    /** Dialog to change the name and the extension of a file (or only the name of a folder). */
    public static void showRename(final Activity a, final File f, final Runnable refresh) {
        final boolean isDir = f.isDirectory();
        String name = f.getName();
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (!isDir && dot > 0 && dot < name.length() - 1) {
            base = name.substring(0, dot);
            ext = name.substring(dot + 1);
        }
        final String oldExt = ext;

        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView l1 = new TextView(a);
        l1.setText(isDir ? "Folder name" : "File name (without the extension)");
        l1.setTextSize(16);
        box.addView(l1);
        final EditText nameEt = new EditText(a);
        nameEt.setText(base);
        nameEt.setSingleLine(true);
        nameEt.setSelectAllOnFocus(true);
        nameEt.setContentDescription(isDir ? "Folder name" : "File name without extension");
        box.addView(nameEt, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final EditText extEt = new EditText(a);
        if (!isDir) {
            TextView l2 = new TextView(a);
            l2.setText("Extension (without the dot, for example txt, apk, mp3). Leave empty for no extension.");
            l2.setTextSize(16);
            l2.setPadding(0, pad / 2, 0, 0);
            box.addView(l2);
            extEt.setText(ext);
            extEt.setSingleLine(true);
            extEt.setContentDescription("Extension without dot. Leave empty for no extension");
            box.addView(extEt, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        ScrollView sv = new ScrollView(a);
        sv.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle(isDir ? "Rename folder" : "Rename / change extension")
                .setView(sv)
                .setPositiveButton("Rename", null)
                .setNegativeButton("Cancel", null)
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String nb = nameEt.getText().toString().trim();
                String ne = isDir ? "" : extEt.getText().toString().trim();
                while (ne.startsWith(".")) ne = ne.substring(1);
                String newName = ne.length() == 0 ? nb : nb + "." + ne;
                if (nb.length() == 0 || newName.indexOf('/') >= 0 || newName.indexOf((char) 0) >= 0
                        || newName.equals(".") || newName.equals("..")) {
                    DetailLog.toast(DetailLog.FILES, a, BAD_NAME_MSG, Toast.LENGTH_LONG).show();
                    return;
                }
                try {
                    if (newName.getBytes("UTF-8").length > 255) {
                        DetailLog.toast(DetailLog.FILES, a, "This name is too long", Toast.LENGTH_LONG).show();
                        return;
                    }
                } catch (Throwable ignored) {
                }
                if (newName.equals(f.getName())) {
                    DetailLog.toast(DetailLog.FILES, a, "Nothing was changed", Toast.LENGTH_SHORT).show();
                    return;
                }
                File target = new File(f.getParentFile(), newName);
                if (target.exists()) {
                    boolean sameItem = false;   // only the letter case differs on a case-insensitive card
                    try {
                        sameItem = target.getCanonicalPath().equalsIgnoreCase(f.getCanonicalPath());
                    } catch (Throwable ignored) {
                    }
                    if (!sameItem) {
                        DetailLog.toast(DetailLog.FILES, a, "A file or folder with this name already exists. Please choose another name.",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                }
                dlg.dismiss();
                boolean extChanged = !isDir && !ne.equalsIgnoreCase(oldExt);
                if (extChanged) {
                    confirmExtension(a, f, target, oldExt, ne, refresh);
                } else {
                    doRename(a, f, target, refresh);
                }
            }
        }));
    }

    private static void confirmExtension(final Activity a, final File f, final File target,
                                         String oldExt, String newExt, final Runnable refresh) {
        String from = oldExt.length() == 0 ? "no extension" : "." + oldExt;
        String to = newExt.length() == 0 ? "no extension" : "." + newExt;
        new AlertDialog.Builder(a)
                .setTitle("Change extension")
                .setMessage("Change the extension from " + from + " to " + to + "? "
                        + "The file may not open properly with other apps after this.")
                .setPositiveButton("Yes, change it", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        doRename(a, f, target, refresh);
                    }
                }))
                .setNegativeButton("No", null)
                .show();
    }

    private static void doRename(final Activity a, final File f, final File target, Runnable refresh) {
        final String oldPath = f.getAbsolutePath();
        Work.run(a, "Renaming, please wait...", new Work.Job() {
            @Override
            public String run() throws Exception {
                boolean ok = f.renameTo(target);
                if (!ok) ok = Util.move(f, target);
                if (!ok) {
                    Logger.log("Rename failed " + oldPath + " -> " + target.getAbsolutePath());
                    return "Could not rename. The name may not be allowed here, or the file is protected.";
                }
                PhotoMarks.moved(a, new File(oldPath), target);
                Logger.log("Renamed " + oldPath + " -> " + target.getAbsolutePath());
                Util.changeStamp = System.currentTimeMillis();
                try {
                    MediaScannerConnection.scanFile(a,
                            new String[]{oldPath, target.getAbsolutePath()}, null, null);
                } catch (Throwable ignored) {
                }
                String msg = "Renamed to " + target.getName();
                if (target.getName().startsWith(".")) {
                    msg += ". The name starts with a dot, so it is now a hidden item.";
                }
                return msg;
            }
        }, refresh);
    }

    private static void doZip(final Activity a, final File f, Runnable refresh) {
        Work.run(a, "Creating zip file, please wait...", new Work.Job() {
            @Override
            public String run() throws Exception {
                File z = Util.zipItem(f);
                Logger.log("Zip created: " + z.getAbsolutePath());
                return "Zip created: " + z.getName();
            }
        }, refresh);
    }

    private static void doExtract(final Activity a, final File f, Runnable refresh) {
        Work.run(a, "Extracting, please wait...", new Work.Job() {
            @Override
            public String run() throws Exception {
                File d = Util.unzip(f);
                Logger.log("Extracted " + f.getAbsolutePath() + " to " + d.getAbsolutePath());
                return "Extracted to folder: " + d.getName();
            }
        }, refresh);
    }

    private static void deleteNow(final Activity a, final File f, final boolean permanent, final Runnable refresh) {
        Work.run(a, "Please wait...", new Work.Job() {
            @Override
            public String run() throws Exception {
                if (Util.isProtectedFromDelete(a, f)) return "A whole storage cannot be deleted";
                if (!f.exists()) return "Already deleted";
                if (permanent) {
                    Util.deleteRecursive(f);
                    Util.scanPath(a, f.getParent());
                    Util.changeStamp = System.currentTimeMillis();
                    if (f.exists()) return "Could not delete everything. Some files may be protected or in use.";
                    return "Deleted permanently";
                }
                Util.changeStamp = System.currentTimeMillis();
                return Util.moveToTrash(a, f) ? "Moved to Trash" : "Could not move to Trash";
            }
        }, refresh);
    }

    /** inTrash: the item is already in Trash, so deleting it is always permanent. Otherwise the person can tick "Delete permanently". */
    private static void confirmDelete(final Activity a, final File f, final boolean inTrash,
                                      final Runnable refresh) {
        if (inTrash) {
            new AlertDialog.Builder(a)
                    .setTitle("Delete")
                    .setMessage("Permanently delete \"" + f.getName() + "\"? This cannot be undone.")
                    .setPositiveButton("Yes", Tap.w(new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            deleteNow(a, f, true, refresh);
                        }
                    }))
                    .setNegativeButton("No", null)
                    .show();
            return;
        }
        FileOps.askDelete(a, "\"" + f.getName() + "\"", false, new FileOps.DeleteChoice() {
            @Override public void chosen(boolean permanent) {
                deleteNow(a, f, permanent, refresh);
            }
        });
    }
}
