package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.media.MediaScannerConnection;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.File;
import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Copy / Cut / Paste, New folder, New file, Compress, Extract (many formats), Properties, Sort. */
public class FileOps {

    private FileOps() {
    }

    public interface Input {
        void ok(String text);
    }

    public interface ExtractDone {
        /** outDir is null when nothing was extracted (cancelled or failed). */
        void done(File outDir);
    }

    // ------------------------------------------------------------------ small input dialog

    public static void prompt(Activity a, String title, String hint, String initial, boolean password,
                              final Input in, final Runnable cancel) {
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(pad, pad / 2, pad, 0);
        final EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setHint(hint);
        et.setContentDescription(hint);
        if (initial != null) {
            et.setText(initial);
            et.setSelectAllOnFocus(true);
        }
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        box.addView(et, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        in.ok(et.getText().toString());
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (cancel != null) cancel.run();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) {
                        if (cancel != null) cancel.run();
                    }
                })
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dlg.show();
    }

    private static boolean validName(String n) {
        return n != null && n.length() > 0 && n.indexOf('/') < 0 && n.indexOf((char) 0) < 0
                && !n.equals(".") && !n.equals("..");
    }

    private static void scan(Context c, File f) {
        try {
            MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath()}, null, null);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ copy / cut / paste

    private static java.util.List<File> clip = new java.util.ArrayList<File>();
    private static boolean clipCut;

    public static boolean hasClip() {
        return !clip.isEmpty();
    }

    public static String clipName() {
        if (clip.isEmpty()) return "";
        return clip.size() == 1 ? clip.get(0).getName() : clip.size() + " items";
    }

    public static void setClip(Context c, File f, boolean cut) {
        java.util.List<File> l = new java.util.ArrayList<File>();
        l.add(f);
        setClipMany(c, l, cut);
    }

    public static void setClipMany(Context c, java.util.List<File> files, boolean cut) {
        clip = new java.util.ArrayList<File>(files);
        clipCut = cut;
        String what = files.size() == 1 ? files.get(0).getName() : files.size() + " items";
        Toast.makeText(c, (cut ? "Cut: " : "Copied: ") + what
                + ". Open the folder where you want it, then choose More options, Paste here.",
                Toast.LENGTH_LONG).show();
    }

    public static void paste(final Activity a, final File destDir, final Runnable refresh) {
        final java.util.List<File> srcs = new java.util.ArrayList<File>(clip);
        final boolean cut = clipCut;
        if (srcs.isEmpty()) {
            Toast.makeText(a, "Nothing to paste", Toast.LENGTH_SHORT).show();
            return;
        }
        Work.run(a, cut ? "Moving, please wait..." : "Copying, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                int ok = 0, skipped = 0;
                String last = "";
                String dp = destDir.getCanonicalPath() + File.separator;
                for (File src : srcs) {
                    if (!src.exists()) { skipped++; continue; }
                    if (src.isDirectory() && dp.startsWith(src.getCanonicalPath() + File.separator)) {
                        skipped++;   // a folder cannot go inside itself
                        continue;
                    }
                    File parent = src.getParentFile();
                    if (cut && parent != null && parent.getCanonicalPath().equals(destDir.getCanonicalPath())) {
                        skipped++;   // already here
                        continue;
                    }
                    File target = Util.uniqueFile(destDir, src.getName());
                    if (cut) {
                        if (src.renameTo(target) || Util.move(src, target)) {
                            ok++;
                            last = target.getName();
                            scan(a, target);
                        } else {
                            skipped++;
                        }
                    } else {
                        try {
                            Util.copyRecursive(src, target);
                            ok++;
                            last = target.getName();
                            scan(a, target);
                        } catch (Exception e) {
                            Util.deleteRecursive(target);
                            Logger.log("copy failed " + src, e);
                            skipped++;
                        }
                    }
                    Logger.log((cut ? "Moved " : "Copied ") + src + " -> " + target);
                }
                if (cut && ok > 0) clip = new java.util.ArrayList<File>();
                Util.changeStamp = System.currentTimeMillis();
                String msg = (cut ? "Moved: " : "Copied: ") + (ok == 1 ? last : ok + " items");
                if (ok == 0) msg = "Nothing was pasted";
                if (skipped > 0) msg += ". Skipped " + skipped + " (already here, inside itself, missing or protected).";
                return msg;
            }
        }, refresh);
    }

    // ------------------------------------------------------------------ several items at once

    public interface DeleteChoice {
        /** permanent = the box "Delete permanently" was ticked: the items do not go to Trash. */
        void chosen(boolean permanent);
    }

    /**
     * The delete question. Normally the items go to Trash; with "Delete permanently" ticked they are
     * deleted for good and will not be found in Trash.
     */
    public static void askDelete(final Activity a, String what, boolean someAlreadyInTrash, final DeleteChoice cb) {
        final String soft = someAlreadyInTrash
                ? "Delete " + what + "? Items already in Trash are deleted permanently. The others go to Trash."
                : "Move " + what + " to Trash? You can restore it later from the Trash button.";
        final String hard = "Permanently delete " + what + "? It will not go to Trash and cannot be undone.";
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(pad, pad / 2, pad, 0);
        final CheckBox perm = new CheckBox(a);
        perm.setText("Delete permanently (do not keep in Trash)");
        perm.setChecked(false);
        box.addView(perm);
        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle("Delete")
                .setMessage(soft)
                .setView(box)
                .setPositiveButton("Yes", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cb.chosen(perm.isChecked());
                    }
                })
                .setNegativeButton("No", null)
                .create();
        perm.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                dlg.setMessage(checked ? hard : soft);
            }
        });
        dlg.show();
    }

    public static void deleteMany(final Activity a, final java.util.List<File> files, final Runnable refresh) {
        if (files.isEmpty()) {
            Toast.makeText(a, "Nothing is selected", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean anyTrash = false;
        for (File f : files) if (Util.isInTrash(f)) anyTrash = true;
        askDelete(a, files.size() + " items", anyTrash, new DeleteChoice() {
            @Override public void chosen(final boolean permanent) {
                Work.run(a, "Please wait...", new Work.Job() {
                    @Override public String run() throws Exception {
                        int ok = 0;
                        java.util.Set<String> parents = new java.util.HashSet<String>();
                        for (File f : files) {
                            String parent = f.getParent();
                            if (permanent || Util.isInTrash(f)) {
                                Util.deleteRecursive(f);
                                if (!f.exists()) {
                                    ok++;
                                    if (parent != null) parents.add(parent);
                                }
                            } else if (Util.moveToTrash(a, f)) {
                                ok++;
                            }
                        }
                        for (String p : parents) Util.scanPath(a, p);
                        Util.changeStamp = System.currentTimeMillis();
                        int bad = files.size() - ok;
                        return "Deleted " + ok + " of " + files.size() + " items" + (permanent ? " permanently" : "")
                                + (bad > 0 ? ". " + bad + " could not be deleted (protected or in use)." : "");
                    }
                }, refresh);
            }
        });
    }

    /** One "Create ZIP File" for one or many selected files and folders (see createZip). */
    public static void compressMany(final Activity a, final java.util.List<File> files, final File dir,
                                    final Runnable refresh) {
        createZip(a, files, dir, files.size() == 1 ? files.get(0).getName() : "Archive", refresh);
    }

    /**
     * The one dialog for zip files. Name of the zip file, a check box "Protect with a password" and, only when it
     * is checked, a password and a confirmation. Unchecked: an ordinary zip and nothing about passwords is asked.
     * The zip is saved in dir (the folder of the selected items). Wrong input keeps the dialog open.
     */
    public static void createZip(final Activity a, final java.util.List<File> files, final File dir,
                                 String defaultName, final Runnable refresh) {
        if (files.isEmpty()) {
            Toast.makeText(a, "Nothing is selected", Toast.LENGTH_SHORT).show();
            return;
        }
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        final EditText nameEt = new EditText(a);
        nameEt.setSingleLine(true);
        nameEt.setHint("Name of the zip file");
        nameEt.setContentDescription("Name of the zip file, edit box");
        nameEt.setText(defaultName == null ? "Archive" : defaultName);
        nameEt.setSelectAllOnFocus(true);
        box.addView(nameEt, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final CheckBox protect = new CheckBox(a);
        protect.setText("Protect with a password");
        protect.setContentDescription("Protect with a password, check box");
        box.addView(protect, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final EditText pw1 = new EditText(a);
        pw1.setSingleLine(true);
        pw1.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pw1.setHint("Password");
        pw1.setContentDescription("Password, edit box");
        pw1.setVisibility(android.view.View.GONE);
        box.addView(pw1, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final EditText pw2 = new EditText(a);
        pw2.setSingleLine(true);
        pw2.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pw2.setHint("Confirm password");
        pw2.setContentDescription("Confirm password, edit box");
        pw2.setVisibility(android.view.View.GONE);
        box.addView(pw2, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        protect.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                pw1.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
                pw2.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
                if (!on) {
                    pw1.setText("");
                    pw2.setText("");
                }
                try {
                    b.announceForAccessibility(on ? "Password fields are now shown" : "Password fields are hidden");
                } catch (Throwable ignored) {
                }
            }
        });

        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(box);
        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle(files.size() == 1 ? "Create ZIP File: " + files.get(0).getName()
                        : "Create ZIP File: " + files.size() + " items")
                .setView(sv)
                .setPositiveButton("Create ZIP File", null)
                .setNegativeButton("Cancel", null)
                .create();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dlg.show();
        // set after show(): a wrong entry must not close the dialog and lose what was typed
        dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                String n = nameEt.getText().toString().trim();
                if (n.toLowerCase(Locale.ROOT).endsWith(".zip")) n = n.substring(0, n.length() - 4).trim();
                if (!validName(n)) {
                    problem(a, nameEt, "Please type a valid name. A name cannot be empty and cannot contain a slash.");
                    return;
                }
                String pw = null;
                if (protect.isChecked()) {
                    String p1 = pw1.getText().toString();
                    String p2 = pw2.getText().toString();
                    if (p1.length() == 0) {
                        problem(a, pw1, "Please type a password");
                        return;
                    }
                    if (!p1.equals(p2)) {
                        problem(a, pw2, "The two passwords are not the same. Please type the password again in Confirm password.");
                        return;
                    }
                    pw = p1;
                }
                dlg.dismiss();
                startZip(a, files, dir, n, pw, refresh);
            }
        });
    }

    private static void problem(Activity a, EditText field, String msg) {
        field.setError(msg);
        field.requestFocus();
        Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
        try {
            field.announceForAccessibility(msg);
        } catch (Throwable ignored) {
        }
    }

    private static void startZip(final Activity a, final java.util.List<File> files, File dir, String name,
                                 final String pw, final Runnable refresh) {
        File d = dir;
        if (d == null) d = files.get(0).getParentFile();
        final File out = Util.uniqueFile(d, name + ".zip");
        Work.run(a, pw == null ? "Creating zip file, please wait..." : "Creating zip file with password, please wait...",
                new Work.Job() {
            @Override public String run() throws Exception {
                int[] skipped = new int[1];
                ArchiveUtil.zipMany(files, out, pw, skipped);
                Util.changeStamp = System.currentTimeMillis();
                scan(a, out);
                Logger.log("Zip created: " + out.getAbsolutePath() + (pw != null ? " (password)" : "") + ", skipped " + skipped[0]);
                return "Created: " + out.getName() + (pw != null ? ", protected with your password" : "")
                        + (skipped[0] > 0 ? ". " + skipped[0] + " item(s) could not be read and were left out." : "");
            }
        }, refresh);
    }

    public static void shareMany(Context c, java.util.List<File> files) {
        try {
            java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<android.net.Uri>();
            for (File f : files) {
                if (f.isFile()) {
                    uris.add(FmFileProvider.getUriForFile(c, f));
                }
            }
            if (uris.isEmpty()) {
                Toast.makeText(c, "Folders cannot be shared. Select files, or zip the folder first.", Toast.LENGTH_LONG).show();
                return;
            }
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE);
            i.setType("*/*");
            i.putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris);
            ClipData cd = ClipData.newRawUri("files", uris.get(0));
            for (int k = 1; k < uris.size(); k++) cd.addItem(new ClipData.Item(uris.get(k)));
            i.setClipData(cd);
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            c.startActivity(android.content.Intent.createChooser(i, "Share"));
        } catch (Throwable t) {
            Logger.log("shareMany error", t);
            Toast.makeText(c, "Cannot share these files", Toast.LENGTH_LONG).show();
        }
    }

    public static void copyPath(Context c, File f) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("path", f.getAbsolutePath()));
            Toast.makeText(c, "Path copied: " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(c, "Cannot copy the path", Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ new folder / new file

    public static void newFolder(final Activity a, final File dir, final Runnable refresh) {
        prompt(a, "New folder", "Folder name", "", false, new Input() {
            @Override public void ok(String text) {
                String n = text.trim();
                if (!validName(n)) {
                    Toast.makeText(a, "Please type a valid name", Toast.LENGTH_LONG).show();
                    newFolder(a, dir, refresh);
                    return;
                }
                File t = new File(dir, n);
                if (t.exists()) {
                    Toast.makeText(a, "A file or folder with this name already exists", Toast.LENGTH_LONG).show();
                } else if (t.mkdirs()) {
                    Util.changeStamp = System.currentTimeMillis();
                    Toast.makeText(a, "Folder created: " + n, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(a, "Could not create the folder here", Toast.LENGTH_LONG).show();
                }
                if (refresh != null) refresh.run();
            }
        }, null);
    }

    public static void newFile(final Activity a, final File dir, final Runnable refresh) {
        prompt(a, "New text file", "File name, for example notes.txt", "", false, new Input() {
            @Override public void ok(String text) {
                String n = text.trim();
                if (!validName(n)) {
                    Toast.makeText(a, "Please type a valid name", Toast.LENGTH_LONG).show();
                    newFile(a, dir, refresh);
                    return;
                }
                File t = new File(dir, n);
                try {
                    if (t.exists()) {
                        Toast.makeText(a, "A file or folder with this name already exists", Toast.LENGTH_LONG).show();
                    } else if (t.createNewFile()) {
                        Util.changeStamp = System.currentTimeMillis();
                        scan(a, t);
                        Toast.makeText(a, "File created: " + n, Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(a, "Could not create the file here", Toast.LENGTH_LONG).show();
                    }
                } catch (Throwable e) {
                    Logger.log("newFile error", e);
                    Toast.makeText(a, "Could not create the file here", Toast.LENGTH_LONG).show();
                }
                if (refresh != null) refresh.run();
            }
        }, null);
    }

    // ------------------------------------------------------------------ compress

    /** Other archive formats (7z, tar, tar.gz). Zip, with or without a password, is "Create ZIP File". */
    public static void compress(final Activity a, final File f, final Runnable refresh) {
        final int[] idx = {2, 3, 4};
        String[] labels = new String[idx.length];
        for (int k = 0; k < idx.length; k++) labels[k] = ArchiveUtil.FORMAT_LABELS[idx[k]];
        new AlertDialog.Builder(a)
                .setTitle("Other archive formats: " + f.getName())
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, final int which) {
                        runCompress(a, f, idx[which], null, refresh);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void runCompress(final Activity a, final File f, final int fmt, final String pw,
                                    final Runnable refresh) {
        Work.run(a, "Creating archive, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                int[] skipped = new int[1];
                File out = ArchiveUtil.create(f, fmt, pw, skipped);
                Util.changeStamp = System.currentTimeMillis();
                scan(a, out);
                Logger.log("Archive created: " + out.getAbsolutePath() + ", skipped " + skipped[0]);
                return "Created: " + out.getName() + (skipped[0] > 0
                        ? ". " + skipped[0] + " item(s) could not be read and were left out." : "");
            }
        }, refresh);
    }

    // ------------------------------------------------------------------ extract

    /** Asks how to extract (also used when another app opens an archive with this File Manager). */
    public static void archiveChoice(final Activity a, final File f, final File destParent,
                                     final ExtractDone cb) {
        final String[] labels = {"Extract to a new folder", "Extract here (same folder)", "Open with another app"};
        new AlertDialog.Builder(a)
                .setTitle(f.getName())
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) extract(a, f, destParent, false, null, cb);
                        else if (which == 1) extract(a, f, destParent, true, null, cb);
                        else {
                            Util.openExternal(a, f);
                            if (cb != null) cb.done(null);
                        }
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (cb != null) cb.done(null);
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) {
                        if (cb != null) cb.done(null);
                    }
                })
                .show();
    }

    public static void extract(final Activity a, final File arch, final File destParent, final boolean direct,
                               final String pw, final ExtractDone cb) {
        extract(a, arch, destParent, direct, pw, cb, -1);
    }

    /** folderChoiceIn: -1 = not asked yet, otherwise ArchiveUtil.SKIP / OVERWRITE / KEEP_BOTH for a folder that exists. */
    private static void extract(final Activity a, final File arch, final File destParent, final boolean direct,
                                final String pw, final ExtractDone cb, final int folderChoiceIn) {
        final File[] res = new File[1];
        final boolean[] needPw = new boolean[1];
        final boolean[] wrong = new boolean[1];
        final String[] report = new String[1];
        final int[] folderChoice = {folderChoiceIn};
        Work.run(a, "Extracting, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                String base = ArchiveUtil.baseName(arch.getName());
                File out;
                File want = null;
                boolean replace = false;
                ArchiveUtil.Resolver resolver = null;
                if (direct) {
                    out = destParent;
                    resolver = fileResolver(a);   // a file that already exists: skip, overwrite or keep both
                } else {
                    want = new File(destParent, base);
                    if (want.exists()) {
                        if (folderChoice[0] < 0) folderChoice[0] = askExists(a, want);
                        if (folderChoice[0] == ArchiveUtil.SKIP) {
                            return "Skipped. \"" + base + "\" already exists here, nothing was extracted";
                        }
                        if (folderChoice[0] == ArchiveUtil.OVERWRITE) {
                            replace = true;   // extract next to it first, and swap only when the extraction worked
                            out = Util.uniqueFile(destParent, base + " (new)");
                        } else {
                            out = Util.uniqueFile(destParent, base);
                        }
                    } else {
                        out = want;
                    }
                }
                ArchiveUtil.Result r;
                try {
                    r = ArchiveUtil.extractInto(arch, out, pw, resolver);
                } catch (ArchiveUtil.PasswordNeededException pe) {
                    if (!direct) Util.deleteRecursive(out);   // only an unfinished attempt, nothing valid is lost
                    needPw[0] = true;
                    wrong[0] = pe.wrong;
                    return null;
                } catch (Exception e) {
                    if (!direct) out.delete();                // removes the folder only if it is empty
                    throw e;
                }
                Util.changeStamp = System.currentTimeMillis();
                Logger.log("Extracted " + arch.getAbsolutePath() + " to " + out.getAbsolutePath() + ": " + r.summary());
                if (r.files + r.dirs == 0) {
                    if (!direct) out.delete();
                    report[0] = r.summary();
                    return "Nothing could be extracted";
                }
                String extra = null;
                if (replace && want != null) {
                    if (Util.moveToTrash(a, want)) {
                        if (out.renameTo(want) || Util.move(out, want)) {
                            out = want;
                            extra = "The old \"" + want.getName() + "\" was replaced. It is in Trash if you need it back.";
                        } else {
                            extra = "The old one is in Trash, and the new one is saved as \"" + out.getName() + "\".";
                        }
                    } else {
                        extra = "The old \"" + want.getName() + "\" could not be removed, so the new one is saved as \""
                                + out.getName() + "\".";
                    }
                }
                scan(a, out);
                res[0] = out;
                if (r.hasProblems() || r.renamed > 0 || r.links > 0 || extra != null) {
                    report[0] = r.summary() + (extra == null ? "" : "\n" + extra);
                }
                return direct ? "Extracted here" : "Extracted to folder: " + out.getName();
            }
        }, new Runnable() {
            @Override public void run() {
                if (needPw[0]) {
                    prompt(a, wrong[0] ? "Wrong password, try again" : "Password needed", "Password", "", true,
                            new Input() {
                                @Override public void ok(String text) {
                                    extract(a, arch, destParent, direct, text, cb, folderChoice[0]);
                                }
                            }, new Runnable() {
                                @Override public void run() {
                                    if (cb != null) cb.done(null);
                                }
                            });
                } else if (report[0] != null) {
                    new AlertDialog.Builder(a)
                            .setTitle("Extraction report")
                            .setMessage(report[0])
                            .setPositiveButton("OK", null)
                            .setOnDismissListener(new DialogInterface.OnDismissListener() {
                                @Override public void onDismiss(DialogInterface d) {
                                    if (cb != null) cb.done(res[0]);
                                }
                            })
                            .show();
                } else if (cb != null) {
                    cb.done(res[0]);
                }
            }
        });
    }

    // ---- questions asked in the middle of an extraction (the job waits for the answer)

    /** A folder or file with the same name exists: Skip, Replace (old one goes to Trash) or Keep both. */
    private static int askExists(final Activity a, final File want) {
        final int[] result = {ArchiveUtil.SKIP};
        final CountDownLatch latch = new CountDownLatch(1);
        final String kind = want.isDirectory() ? "folder" : "file";
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (a.isFinishing()) {
                    latch.countDown();
                    return;
                }
                final String[] labels = {"Skip (do not extract)",
                        "Replace (the old " + kind + " goes to Trash)",
                        "Keep both (the new one gets a number)"};
                new AlertDialog.Builder(a)
                        .setTitle("Already exists")
                        .setMessage("A " + kind + " named \"" + want.getName() + "\" already exists here. What should be done?")
                        .setItems(labels, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                result[0] = which == 0 ? ArchiveUtil.SKIP
                                        : (which == 1 ? ArchiveUtil.OVERWRITE : ArchiveUtil.KEEP_BOTH);
                            }
                        })
                        .setOnDismissListener(new DialogInterface.OnDismissListener() {
                            @Override public void onDismiss(DialogInterface d) {
                                latch.countDown();
                            }
                        })
                        .show();
            }
        });
        try {
            latch.await(15, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return result[0];
    }

    /** One decision for the files that already exist; "do this for all" remembers the answer. */
    private static ArchiveUtil.Resolver fileResolver(final Activity a) {
        final int[] sticky = {-1};
        return new ArchiveUtil.Resolver() {
            @Override public int resolve(File existing) {
                if (sticky[0] >= 0) return sticky[0];
                final boolean[] all = new boolean[1];
                int d = askFile(a, existing, all);
                if (all[0]) sticky[0] = d;
                return d;
            }
        };
    }

    private static int askFile(final Activity a, final File existing, final boolean[] all) {
        final int[] result = {ArchiveUtil.SKIP};
        final CountDownLatch latch = new CountDownLatch(1);
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                if (a.isFinishing()) {
                    latch.countDown();
                    return;
                }
                int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
                LinearLayout box = new LinearLayout(a);
                box.setPadding(pad, pad / 2, pad, 0);
                final CheckBox every = new CheckBox(a);
                every.setText("Do this for all the other files that already exist");
                box.addView(every);
                new AlertDialog.Builder(a)
                        .setTitle("File already exists")
                        .setMessage("\"" + existing.getName() + "\" is already in " + existing.getParent()
                                + ". The file in the archive has the same name.")
                        .setView(box)
                        .setPositiveButton("Overwrite", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                result[0] = ArchiveUtil.OVERWRITE;
                                all[0] = every.isChecked();
                            }
                        })
                        .setNegativeButton("Skip", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                result[0] = ArchiveUtil.SKIP;
                                all[0] = every.isChecked();
                            }
                        })
                        .setNeutralButton("Keep both", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                result[0] = ArchiveUtil.KEEP_BOTH;
                                all[0] = every.isChecked();
                            }
                        })
                        .setOnDismissListener(new DialogInterface.OnDismissListener() {
                            @Override public void onDismiss(DialogInterface d) {
                                latch.countDown();
                            }
                        })
                        .show();
            }
        });
        try {
            latch.await(15, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return result[0];
    }

    // ------------------------------------------------------------------ properties

    public static void properties(final Activity a, final File f) {
        new Thread(new Runnable() {
            @Override public void run() {
                final long[] cnt = new long[3];   // bytes, files, folders
                try {
                    count(f, cnt, 0);
                } catch (Throwable ignored) {
                }
                StringBuilder sb = new StringBuilder();
                sb.append("Name: ").append(f.getName()).append("\n");
                sb.append("Location: ").append(f.getParent()).append("\n");
                if (f.isDirectory()) {
                    sb.append("Type: Folder\n");
                    sb.append("Contains: ").append(cnt[1]).append(cnt[1] == 1 ? " file, " : " files, ")
                            .append(cnt[2]).append(cnt[2] == 1 ? " folder\n" : " folders\n");
                } else {
                    String e = Util.ext(f.getName());
                    sb.append("Type: ").append(e.length() == 0 ? "File" : e.toUpperCase(Locale.ROOT) + " file")
                            .append(" (").append(Util.mimeFor(f)).append(")\n");
                }
                sb.append("Size: ").append(Util.humanSize(cnt[0])).append(" (").append(cnt[0]).append(" bytes)\n");
                sb.append("Modified: ").append(DateFormat.getDateTimeInstance().format(new Date(f.lastModified())))
                        .append("\n");
                sb.append("Can read: ").append(f.canRead() ? "yes" : "no")
                        .append(", can write: ").append(f.canWrite() ? "yes" : "no")
                        .append(", hidden: ").append(f.getName().startsWith(".") ? "yes" : "no");
                final String msg = sb.toString();
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (a.isFinishing()) return;
                        new AlertDialog.Builder(a)
                                .setTitle("Properties")
                                .setMessage(msg)
                                .setPositiveButton("Close", null)
                                .setNeutralButton("Copy path", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int w) {
                                        copyPath(a, f);
                                    }
                                })
                                .show();
                    }
                });
            }
        }).start();
    }

    static void count(File f, long[] cnt, int depth) {
        if (depth > 0 && f.isDirectory() && Util.isSymlink(f)) return;   // shortcuts are not followed
        if (f.isDirectory()) {
            if (depth > 0) cnt[2]++;
            File[] kids = f.listFiles();
            if (kids != null && depth < 64) {
                for (File k : kids) count(k, cnt, depth + 1);
            }
        } else {
            cnt[0] += f.length();
            if (depth > 0) cnt[1]++;
        }
    }

    // ------------------------------------------------------------------ sort

    public static final String[] SORT_LABELS = {
            "Name (A to Z)", "Date (newest first)", "Size (largest first)", "Type (by extension)"
    };

    public static void chooseSort(final Activity a, final Runnable refresh) {
        new AlertDialog.Builder(a)
                .setTitle("Sort by")
                .setSingleChoiceItems(SORT_LABELS, Util.sortMode, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        Util.sortMode = which;
                        d.dismiss();
                        if (refresh != null) refresh.run();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }
}
