package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Saves a copy of a file that another app opened in this File Manager ("Open with").
 *
 * 1. The person chooses Internal Storage or the Memory Card (or the system folder picker).
 * 2. The person browses to a folder and may change the file name.
 * 3. The file is copied: first to a hidden ".part" file, then renamed, so a half copy is never left behind
 *    and an existing file is never replaced (a number is added to the name instead).
 *
 * The original is only read. Everything has a text name for TalkBack and Jieshuo, and the result is announced.
 */
public class SaveActivity extends Activity {

    private static final int REQ_TREE = 7301;
    private static final long SPACE_MARGIN = 8L * 1024 * 1024;

    private static final int MODE_STORAGE = 0, MODE_FOLDER = 1;
    private static final int K_INTERNAL = 0, K_SD = 1, K_SYSTEM = 2, K_UP = 3, K_DIR = 4;

    private static final class Row {
        final int kind;
        final File file;
        Row(int kind, File file) {
            this.kind = kind;
            this.file = file;
        }
    }

    private interface Saver {
        /** Copies the file and returns where it was saved (for the message). */
        String save() throws Exception;
    }

    private Uri src;
    private String name;
    private long size = -1;
    private int mode = MODE_STORAGE;
    private File volumeRoot;
    private File dir;
    private File sdRoot;

    private TextView status;
    private EditText nameBox;
    private Button saveHere, newFolder;
    private ListView list;
    private ArrayAdapter<String> adapter;
    private final List<String> labels = new ArrayList<String>();
    private final List<Row> rows = new ArrayList<Row>();

    private volatile boolean cancelled = false;
    private boolean busy = false;
    private String keepToken;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        src = getIntent().getData();
        if (src == null) {
            finish();
            return;
        }
        String raw = getIntent().getStringExtra(ExternalSave.EXTRA_NAME);
        if (raw == null || raw.length() == 0) raw = src.getLastPathSegment();
        name = ExternalOpenActivity.cleanName(raw, null);
        size = ExternalSource.sizeOf(getContentResolver(), src);
        if (size < 0 && "file".equals(src.getScheme()) && src.getPath() != null) {
            size = new File(src.getPath()).length();
        }
        sdRoot = Util.sdCardRoot(this);
        keepToken = "save:" + System.identityHashCode(this);
        setTitle("Save a copy");

        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Save a copy of " + name);
        title.setTextSize(20);
        Util.setHeading(title);
        root.addView(title, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, pad / 2, 0, pad / 2);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        nameBox = new EditText(this);
        nameBox.setSingleLine(true);
        nameBox.setInputType(InputType.TYPE_CLASS_TEXT);
        nameBox.setHint("File name");
        nameBox.setContentDescription("File name. You can change it before saving.");
        nameBox.setText(name);
        nameBox.setSelectAllOnFocus(true);
        root.addView(nameBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        saveHere = new Button(this);
        saveHere.setAllCaps(false);
        saveHere.setText("Save here");
        newFolder = new Button(this);
        newFolder.setAllCaps(false);
        newFolder.setText("New folder");
        newFolder.setContentDescription("Make a new folder here");
        buttons.addView(saveHere, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(newFolder, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(buttons, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        list = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int position, long id) {
                if (!busy && position >= 0 && position < rows.size()) onRow(rows.get(position));
            }
        });
        saveHere.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveInCurrentFolder();
            }
        });
        newFolder.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dir == null) return;
                FileOps.newFolder(SaveActivity.this, dir, new Runnable() {
                    @Override public void run() {
                        showFolder(dir);
                    }
                });
            }
        });

        showStorageChoice();
    }

    // ------------------------------------------------------------------ permission

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    // ------------------------------------------------------------------ screens

    private void show(String statusText) {
        adapter.notifyDataSetChanged();
        status.setText(statusText);
        status.announceForAccessibility(statusText);
    }

    private void showStorageChoice() {
        mode = MODE_STORAGE;
        dir = null;
        volumeRoot = null;
        saveHere.setVisibility(View.GONE);
        newFolder.setVisibility(View.GONE);
        labels.clear();
        rows.clear();
        boolean access = hasAccess();
        if (access) {
            labels.add("Internal Storage");
            rows.add(new Row(K_INTERNAL, null));
            if (sdRoot != null) {
                labels.add("Memory Card");
                rows.add(new Row(K_SD, sdRoot));
            }
        }
        labels.add("Choose a folder with the system folder picker");
        rows.add(new Row(K_SYSTEM, null));
        String s = "Choose where to save. " + (size >= 0 ? "Size " + Util.humanSize(size) + "." : "");
        if (!access) {
            s += " All files access is off, so the system folder picker is used. You can allow All files access "
                    + "for File Manager in the phone settings to browse the storage here.";
        }
        show(s);
    }

    private void showFolder(File d) {
        mode = MODE_FOLDER;
        dir = d;
        saveHere.setVisibility(View.VISIBLE);
        newFolder.setVisibility(View.VISIBLE);
        saveHere.setContentDescription("Save here, in " + folderTitle(d));
        labels.clear();
        rows.clear();
        boolean atRoot = d.equals(volumeRoot);
        File parent = d.getParentFile();
        labels.add(atRoot || parent == null ? "Back to the storage choice"
                : "Up one level, to " + folderTitle(parent));
        rows.add(new Row(K_UP, parent));
        File[] kids = d.listFiles();
        List<File> folders = new ArrayList<File>();
        if (kids != null) {
            boolean hidden = Util.showHidden(this);
            for (File k : kids) {
                if (!k.isDirectory()) continue;
                if (!hidden && k.getName().startsWith(".")) continue;
                folders.add(k);
            }
        }
        File[] sorted = folders.toArray(new File[0]);
        Arrays.sort(sorted, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File k : sorted) {
            labels.add(k.getName() + ", folder");
            rows.add(new Row(K_DIR, k));
        }
        String s = "Folder: " + folderTitle(d) + ". Path " + d.getAbsolutePath() + ". "
                + (sorted.length == 0 ? "No folders inside." : sorted.length + (sorted.length == 1 ? " folder" : " folders") + " inside.")
                + " Choose Save here to save in this folder.";
        show(s);
        list.setSelection(0);
    }

    private String folderTitle(File d) {
        if (d.equals(Util.internalRoot())) return "Internal Storage";
        if (sdRoot != null && d.equals(sdRoot)) return "Memory Card";
        String n = d.getName();
        return n.length() == 0 ? d.getAbsolutePath() : n;
    }

    private void onRow(Row r) {
        switch (r.kind) {
            case K_INTERNAL:
                volumeRoot = Util.internalRoot();
                showFolder(volumeRoot);
                break;
            case K_SD:
                volumeRoot = r.file;
                showFolder(volumeRoot);
                break;
            case K_SYSTEM:
                openSystemPicker();
                break;
            case K_UP:
                if (r.file == null || dir == null || dir.equals(volumeRoot)) showStorageChoice();
                else showFolder(r.file);
                break;
            case K_DIR:
                showFolder(r.file);
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------------ choosing

    private String chosenName() {
        String typed = nameBox.getText().toString();
        String n = ExternalOpenActivity.cleanName(typed.trim().length() == 0 ? name : typed, null);
        // keep the ending of the original if the person removed it
        if (Util.ext(n).length() == 0 && Util.ext(name).length() > 0) n = n + "." + Util.ext(name);
        return n;
    }

    private void saveInCurrentFolder() {
        if (dir == null || busy) return;
        final File target = dir;
        final String fname = chosenName();
        if (!target.canWrite()) {
            say("This folder cannot be written to. Please choose another folder.");
            return;
        }
        runSave(new Saver() {
            @Override public String save() throws Exception {
                return saveToDir(target, fname);
            }
        });
    }

    private void openSystemPicker() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            startActivityForResult(i, REQ_TREE);
        } catch (Throwable t) {
            Logger.log("System folder picker failed", t);
            say("The system folder picker is not available on this phone.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TREE) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            say("No folder chosen.");
            return;
        }
        final Uri tree = data.getData();
        final String fname = chosenName();
        runSave(new Saver() {
            @Override public String save() throws Exception {
                return saveToTree(tree, fname);
            }
        });
    }

    // ------------------------------------------------------------------ saving

    private void runSave(final Saver saver) {
        busy = true;
        cancelled = false;
        KeepAliveService.begin(this, keepToken, "Saving " + name, false, SaveActivity.class, null);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Saving")
                .setMessage("Saving " + name + ", please wait...")
                .setCancelable(false)
                .setNegativeButton("Cancel saving", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancelled = true;
                    }
                })
                .create();
        dlg.show();
        new Thread(new Runnable() {
            @Override public void run() {
                String where = null;
                String error = null;
                try {
                    where = saver.save();
                } catch (Throwable t) {
                    if (!cancelled) {
                        Logger.log("Save failed for " + src, t);
                        error = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    }
                }
                final String fw = where;
                final String fe = error;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try {
                            dlg.dismiss();
                        } catch (Throwable ignored) {
                        }
                        busy = false;
                        KeepAliveService.end(SaveActivity.this, keepToken);
                        if (cancelled) {
                            say("Saving was cancelled. Nothing was saved.");
                        } else if (fe != null) {
                            say("Could not save: " + fe + ". Please choose another place.");
                        } else {
                            String m = "Saved: " + fw;
                            Toast.makeText(SaveActivity.this, m, Toast.LENGTH_LONG).show();
                            status.announceForAccessibility(m);
                            finish();
                        }
                    }
                });
            }
        }).start();
    }

    private String saveToDir(File target, String fname) throws Exception {
        if (!target.isDirectory() || !target.canWrite()) throw new IOException("This folder cannot be written to");
        if (size > 0 && target.getUsableSpace() < size + SPACE_MARGIN) {
            throw new IOException("There is not enough free space in this storage");
        }
        File out = Util.uniqueFile(target, fname);   // an existing file is never replaced
        String root = target.getCanonicalPath() + File.separator;
        if (!out.getCanonicalPath().startsWith(root)) throw new IOException("Bad file name");
        File part = new File(target, "." + out.getName() + ".part");
        InputStream in = getContentResolver().openInputStream(src);
        if (in == null) throw new FileNotFoundException("The other app did not give the file");
        boolean ok = false;
        FileOutputStream fo = new FileOutputStream(part);
        try {
            copy(in, fo);
            fo.flush();
            try {
                fo.getFD().sync();
            } catch (Throwable ignored) {
            }
            ok = true;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            try {
                fo.close();
            } catch (Throwable ignored) {
            }
            if (!ok) part.delete();   // never leave a half copy
        }
        if (!part.renameTo(out)) {
            part.delete();
            throw new IOException("Could not finish saving the file");
        }
        Util.scanPath(this, out.getAbsolutePath());
        return out.getAbsolutePath();
    }

    private String saveToTree(Uri tree, String fname) throws Exception {
        ContentResolver r = getContentResolver();
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Util.ext(fname).toLowerCase(Locale.ROOT));
        if (mime == null) mime = "application/octet-stream";
        Uri created = DocumentsContract.createDocument(r, parent, mime, fname);
        if (created == null) throw new IOException("Could not create the file in that folder");
        InputStream in = r.openInputStream(src);
        if (in == null) {
            try {
                DocumentsContract.deleteDocument(r, created);
            } catch (Throwable ignored) {
            }
            throw new FileNotFoundException("The other app did not give the file");
        }
        boolean ok = false;
        OutputStream out = null;
        try {
            out = r.openOutputStream(created);
            if (out == null) throw new IOException("Could not write in that folder");
            copy(in, out);
            out.flush();
            ok = true;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            if (!ok) {
                try {
                    DocumentsContract.deleteDocument(r, created);   // never leave a half copy
                } catch (Throwable ignored) {
                }
            }
        }
        return "in the folder you chose";
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (cancelled) throw new IOException("Cancelled");
            out.write(buf, 0, n);
        }
    }

    // ------------------------------------------------------------------ misc

    private void say(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        status.setText(text);
        status.announceForAccessibility(text);
    }

    @Override
    public void onBackPressed() {
        if (busy) return;   // the saving dialog has its own Cancel button
        if (mode == MODE_FOLDER && dir != null) {
            File parent = dir.getParentFile();
            if (dir.equals(volumeRoot) || parent == null) showStorageChoice();
            else showFolder(parent);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Close without saving?")
                .setMessage("The file will not be saved.")
                .setPositiveButton("Close", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        finish();
                    }
                })
                .setNegativeButton("Keep choosing", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        KeepAliveService.end(this, keepToken);
        super.onDestroy();
    }
}
