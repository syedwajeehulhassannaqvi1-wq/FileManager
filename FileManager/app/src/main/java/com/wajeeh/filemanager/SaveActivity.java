package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Saves files that another app shared with this File Manager ("Share"), or opened in it ("Open with").
 *
 * 1. Six buttons: Internal Storage, Memory Card, Downloads, Audio, Video, Documents.
 * 2. The person browses to a folder, may change the file name, and presses Save.
 * 3. Each file is first copied to a hidden ".part" file and then renamed, so a half copy is never left
 *    behind and an existing file is never replaced (a number is added to the name instead).
 *
 * On Android 7 to 10 the Memory Card can only be written through Android's own folder screen.
 */
public class SaveActivity extends Activity {

    /** Intent extras used by ReceiveActivity ("Share"). */
    static final String EXTRA_URIS = "uris";
    static final String EXTRA_SHARED_TEXT = "shared_text";

    private static final int REQ_TREE = 7301;
    private static final int REQ_PERMISSION = 7302;
    private static final long SPACE_MARGIN = 8L * 1024 * 1024;

    private static final int MODE_STORAGE = 0, MODE_FOLDER = 1, MODE_BOTH = 2;
    private static final int K_UP = 0, K_DIR = 1, K_OPEN = 2, K_SYSTEM = 3;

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

    private final List<Uri> sources = new ArrayList<Uri>();
    private String sharedText;
    private String bothType;    // Audio, Video or Documents: the list shows both storages
    private String pendingType;
    private File pendingRoot;   // chosen before storage access was allowed
    private LinearLayout choices;
    private ScrollView choicesScroll;   // six buttons may not fit on a small screen
    private volatile int savedCount;
    private String name;
    private long size = -1;
    private int mode = MODE_STORAGE;
    private File volumeRoot;
    private File dir;
    private File sdRoot;

    private TextView status;
    private EditText nameBox;
    private Button newFolder;
    private static final int MENU_SAVE = 1;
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
        Intent in = getIntent();
        sharedText = in.getStringExtra(EXTRA_SHARED_TEXT);
        ArrayList<Uri> many = in.getParcelableArrayListExtra(EXTRA_URIS);
        if (many != null) sources.addAll(many);
        if (sources.isEmpty() && in.getData() != null) sources.add(in.getData());
        if (sources.isEmpty() && sharedText == null) {
            finish();
            return;
        }
        if (sharedText != null) {
            name = "Shared text.txt";
            try {
                size = sharedText.getBytes("UTF-8").length;
            } catch (IOException ignored) {
            }
        } else if (sources.size() == 1) {
            name = nameOf(sources.get(0), in.getStringExtra(ExternalSave.EXTRA_NAME));
            size = sizeOf(sources.get(0));
        } else {
            name = sources.size() + " files";
            size = 0;
            for (Uri u : sources) size += Math.max(0, sizeOf(u));
        }
        sdRoot = Util.sdCardRoot(this);
        keepToken = "save:" + System.identityHashCode(this);
        setTitle("Save in File Manager");

        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Save " + name);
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

        if (sources.size() > 1) nameBox.setVisibility(View.GONE);

        choices = new LinearLayout(this);
        choices.setOrientation(LinearLayout.VERTICAL);
        addChoice("Internal Storage (Mobile)", new View.OnClickListener() {
            @Override public void onClick(View v) {
                openStorage(Util.internalRoot());
            }
        });
        addChoice("Memory Card (SD Card)", new View.OnClickListener() {
            @Override public void onClick(View v) {
                sdRoot = Util.sdCardRoot(SaveActivity.this);   // the card may have been inserted just now
                if (sdRoot == null) say("No memory card found.");
                else if (Build.VERSION.SDK_INT < 30) openSystemPicker();
                else openStorage(sdRoot);
            }
        });
        addChoice("Downloads (Mobile Downloads Folder)", new View.OnClickListener() {
            @Override public void onClick(View v) {
                openStorage(Util.downloadsDir());
            }
        });
        addFolderChoice("Audio (Music Folder)", Environment.DIRECTORY_MUSIC);
        addFolderChoice("Video (Movies Folder)", Environment.DIRECTORY_MOVIES);
        addFolderChoice("Documents (Documents Folder)", Environment.DIRECTORY_DOCUMENTS);
        choicesScroll = new ScrollView(this);
        choicesScroll.addView(choices);
        root.addView(choicesScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        newFolder = new Button(this);
        newFolder.setAllCaps(false);
        newFolder.setText("New folder");
        newFolder.setContentDescription("Make a new folder here");
        buttons.addView(newFolder, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(buttons, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        list = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        list.setOnItemClickListener(Tap.w(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int position, long id) {
                if (!busy && position >= 0 && position < rows.size()) onRow(rows.get(position));
            }
        }));
        newFolder.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dir == null) return;
                FileOps.newFolder(SaveActivity.this, dir, new Runnable() {
                    @Override public void run() {
                        showFolder(dir);
                    }
                });
            }
        }));

        showStorageChoice();
    }

    // ------------------------------------------------------------------ the Save button

    /**
     * The Save button is in the bar at the top of the screen, at the right end, just under the status bar.
     * Its name is exactly "Save": screen readers (TalkBack, Jieshuo) say "Save, button" and a double tap saves
     * the file in the folder that is open. Which folder it is, is told by the status line, not by the button.
     */
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuItem m = menu.add(Menu.NONE, MENU_SAVE, Menu.NONE, "Save");
        m.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_SAVE) {
            onSavePressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void onSavePressed() {
        if (busy) return;   // a save is already running: a second tap never saves twice
        if (dir == null) {
            say("Choose a folder first, then press Save.");
            return;
        }
        saveInCurrentFolder();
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

    private void addChoice(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(18);
        b.setMinHeight((int) (64 * getResources().getDisplayMetrics().density));
        b.setOnClickListener(Tap.w(click));
        choices.addView(b, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addFolderChoice(String text, final String type) {
        addChoice(text, new View.OnClickListener() {
            @Override public void onClick(View v) {
                openBoth(type);
            }
        });
    }

    private void openBoth(String type) {
        if (busy) return;
        if (!hasAccess()) {
            pendingType = type;
            pendingRoot = null;
            askAccess();
            return;
        }
        bothType = type;
        publicDir(type).mkdirs();
        showBoth();
    }

    private void showBoth() {
        setTitle("File Manager");
        status.setVisibility(View.GONE);
        mode = MODE_BOTH;
        dir = null;
        volumeRoot = null;
        sdRoot = Util.sdCardRoot(this);
        newFolder.setVisibility(View.GONE);
        choicesScroll.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        labels.clear();
        rows.clear();
        addRow("Back to the storage choice", K_UP, null);
        addVolume("", Util.internalRoot());
        if (sdRoot == null) {
            list.announceForAccessibility("No memory card found.");
            adapter.notifyDataSetChanged();
        } else {
            if (Build.VERSION.SDK_INT < 30) addRow("Choose another folder", K_SYSTEM, null);
            else addVolume(" 2", sdRoot);
            adapter.notifyDataSetChanged();
        }
        list.setSelection(0);
    }

    /** The main folder of one storage, then its folders; Music, Movies or Documents comes first. */
    private void addVolume(String mark, File root) {
        addRow("Main folder" + mark, K_OPEN, root);   // no storage name; " 2" is the second storage
        List<File> folders = foldersIn(root);
        for (int i = 0; i < folders.size(); i++) {
            if (folders.get(i).getName().equalsIgnoreCase(bothType)) {
                folders.add(0, folders.remove(i));
                break;
            }
        }
        for (File k : folders) addRow(k.getName() + ", folder" + mark, K_OPEN, k);
    }

    private void addRow(String label, int kind, File file) {
        labels.add(label);
        rows.add(new Row(kind, file));
    }

    private List<File> foldersIn(File d) {
        List<File> folders = new ArrayList<File>();
        File[] kids = d.listFiles();
        if (kids != null) {
            boolean hidden = Util.showHidden(this);
            for (File k : kids) {
                if (!k.isDirectory()) continue;
                if (!hidden && k.getName().startsWith(".")) continue;
                folders.add(k);
            }
        }
        Collections.sort(folders, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        return folders;
    }

    private void goBack() {
        if (mode == MODE_FOLDER && bothType != null) showBoth();
        else showStorageChoice();
    }

    private void openStorage(File where) {
        if (busy) return;
        bothType = null;
        if (!hasAccess()) {
            pendingRoot = where;
            pendingType = null;
            askAccess();
            return;
        }
        if (!where.equals(sdRoot) && !where.isDirectory() && !where.mkdirs()) {
            say("This folder could not be opened. Please choose another place.");
            return;
        }
        volumeRoot = where;
        showFolder(where);
    }

    private void askAccess() {
        say("Please allow storage access for File Manager, then come back here.");
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                } catch (Throwable t) {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            } else {
                requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION);
            }
        } catch (Throwable t) {
            Logger.log("Cannot ask for storage access", t);
            say("Please allow storage access in the phone settings.");
        }
    }

    private void openPending() {
        if ((pendingRoot == null && pendingType == null) || !hasAccess()) return;
        File where = pendingRoot;
        String type = pendingType;
        pendingRoot = null;
        pendingType = null;
        if (type != null) openBoth(type);
        else openStorage(where);
    }

    @Override
    protected void onResume() {
        super.onResume();
        openPending();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQ_PERMISSION) openPending();
    }

    private void showStorageChoice() {
        setTitle("Save in File Manager");
        status.setVisibility(View.VISIBLE);
        mode = MODE_STORAGE;
        bothType = null;
        dir = null;
        volumeRoot = null;
        newFolder.setVisibility(View.GONE);
        list.setVisibility(View.GONE);
        choicesScroll.setVisibility(View.VISIBLE);
        labels.clear();
        rows.clear();
        show("Choose where to save. " + (size >= 0 ? "Size " + Util.humanSize(size) + "." : ""));
    }

    private void showFolder(File d) {
        setTitle("File Manager");
        status.setVisibility(View.GONE);
        mode = MODE_FOLDER;
        dir = d;
        choicesScroll.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        newFolder.setVisibility(View.VISIBLE);
        labels.clear();
        rows.clear();
        boolean atRoot = d.equals(volumeRoot);
        File parent = d.getParentFile();
        labels.add(atRoot || parent == null ? (bothType == null ? "Back to the storage choice" : "Back to the folder list")
                : "Up one level");
        rows.add(new Row(K_UP, parent));
        List<File> sorted = foldersIn(d);
        for (File k : sorted) {
            labels.add(k.getName() + ", folder");
            rows.add(new Row(K_DIR, k));
        }
        adapter.notifyDataSetChanged();
        list.announceForAccessibility("Folder opened. " + sorted.size() + " folders. Press Save, at the top right, to save here.");
        list.setSelection(0);
    }

    private static File publicDir(String type) {
        return Environment.getExternalStoragePublicDirectory(type);
    }

    private String folderTitle(File d) {
        if (d.equals(Util.downloadsDir())) return "Downloads";
        if (d.equals(publicDir(Environment.DIRECTORY_MUSIC))) return "Audio";
        if (d.equals(publicDir(Environment.DIRECTORY_MOVIES))) return "Video";
        if (d.equals(publicDir(Environment.DIRECTORY_DOCUMENTS))) return "Documents";
        if (d.equals(Util.internalRoot())) return "Internal Storage";
        if (sdRoot != null && d.equals(sdRoot)) return "Memory Card";
        String n = d.getName();
        return n.length() == 0 ? d.getAbsolutePath() : n;
    }

    private void onRow(Row r) {
        switch (r.kind) {
            case K_UP:
                if (r.file == null || dir == null || dir.equals(volumeRoot)) goBack();
                else showFolder(r.file);
                break;
            case K_OPEN:
                volumeRoot = r.file;   // Back from here returns to the combined list
                showFolder(r.file);
                break;
            case K_SYSTEM:
                openSystemPicker();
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
        if (sources.size() > 1) return name;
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
                return saveAll(target, null, fname);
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
                return saveAll(null, tree, fname);
            }
        });
    }

    // ------------------------------------------------------------------ saving

    private void runSave(final Saver saver) {
        busy = true;
        cancelled = false;
        savedCount = 0;
        lostItems = 0;
        folderProblem = null;
        KeepAliveService.begin(this, keepToken, "Saving " + name, false, SaveActivity.class, null);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Saving")
                .setMessage("Saving " + name + ", please wait...")
                .setCancelable(false)
                .setNegativeButton("Cancel saving", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancelled = true;
                    }
                }))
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
                        Logger.log("Save failed for " + sources, t);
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
                        if (cancelled && !(fw != null && fe == null)) {
                            say("Saving was cancelled. " + (savedCount == 0 ? "Nothing was saved."
                                    : savedCount + " files were already saved."));
                        } else if (fe != null) {
                            say("Could not save: " + fe + ". " + (savedCount == 0 ? "" : savedCount + " files were saved. ")
                                    + "Please choose another place.");
                        } else {
                            Util.changeStamp = System.currentTimeMillis();
                            String m = "Saved: " + fw;
                            DetailLog.toast(DetailLog.FILES, SaveActivity.this, m, Toast.LENGTH_LONG).show();
                            status.announceForAccessibility(m);
                            finish();
                        }
                    }
                });
            }
        }).start();
    }

    private String nameOf(Uri u, String given) {
        String raw = given;
        String mime = null;
        Cursor c = null;
        try {
            mime = getContentResolver().getType(u);
            if (raw == null || raw.length() == 0) {
                c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) raw = c.getString(0);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (raw == null || raw.length() == 0) raw = u.getLastPathSegment();
        return ExternalOpenActivity.cleanName(raw, mime);
    }

    private long sizeOf(Uri u) {
        long n = ExternalSource.sizeOf(getContentResolver(), u);
        if (n < 0 && "file".equals(u.getScheme()) && u.getPath() != null) n = new File(u.getPath()).length();
        return n;
    }

    /** Saves everything into a folder (target) or into the folder chosen in Android's screen (tree). */
    private String saveAll(File target, Uri tree, String fname) throws Exception {
        if (sharedText != null) {
            return saveOne(target, tree, new ByteArrayInputStream(sharedText.getBytes("UTF-8")), fname);
        }
        String where = null;
        Exception problem = null;
        for (Uri u : sources) {
            if (cancelled) throw new IOException("Cancelled");
            try {
                if (isFolder(u)) {   // a whole folder: everything inside it is copied, subfolders too
                    where = saveFolder(u, target, tree == null ? null
                            : DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
                            sources.size() == 1 ? fname : nameOf(u, null), 0);
                    continue;
                }
                InputStream in = getContentResolver().openInputStream(u);
                if (in == null) throw new FileNotFoundException("The other app did not give the file");
                where = saveOne(target, tree, in, sources.size() == 1 ? fname : nameOf(u, null));
                savedCount++;
            } catch (Exception e) {
                Logger.log("Copy failed " + u, e);
                if (problem == null) problem = e;
            }
        }
        if (problem == null && lostItems > 0) problem = folderProblem;
        if (problem != null) {   // the message also tells how many were saved
            if (lostItems > 0) {
                throw new IOException(lostItems + " items inside the shared folder could not be read, the other app may"
                        + " allow only limited access (" + folderProblem.getMessage() + ")");
            }
            throw problem;
        }
        if (sources.size() == 1) return where;
        return savedCount + " files in " + (target == null ? "the folder you chose" : target.getAbsolutePath());
    }

    /** Copies one stream and closes it. */
    private String saveOne(File target, Uri tree, InputStream in, String fname) throws Exception {
        try {
            return target != null ? saveToDir(target, in, fname) : saveToTree(tree, in, fname);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private String saveToDir(File target, InputStream in, String fname) throws Exception {
        if (!target.isDirectory() || !target.canWrite()) throw new IOException("This folder cannot be written to");
        if (size > 0 && sources.size() <= 1 && target.getUsableSpace() < size + SPACE_MARGIN) {
            throw new IOException("There is not enough free space in this storage");
        }
        File out = Util.uniqueFile(target, fname);   // an existing file is never replaced
        String root = target.getCanonicalPath() + File.separator;
        if (!out.getCanonicalPath().startsWith(root)) throw new IOException("Bad file name");
        File part = new File(target, "." + out.getName() + ".part");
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
                fo.close();
            } catch (Throwable ignored) {
            }
            if (!ok) part.delete();   // never leave a half copy
        }
        if (!part.renameTo(out)) {
            part.delete();
            throw new IOException("Could not finish saving the file");
        }
        DetailLog.add(DetailLog.FILES, "Saved: " + out.getAbsolutePath());
        Arrivals.mark(out);
        Util.scanPath(this, out.getAbsolutePath());
        return out.getAbsolutePath();
    }

    private String saveToTree(Uri tree, InputStream in, String fname) throws Exception {
        return saveToDoc(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), in, fname);
    }

    private int lostItems = 0;
    private Exception folderProblem = null;

    private boolean isFolder(Uri u) {
        try {
            if ("file".equals(u.getScheme()) && u.getPath() != null) return new File(u.getPath()).isDirectory();
            if (!"content".equals(u.getScheme())) return false;
            if (DocumentsContract.isTreeUri(u) && !DocumentsContract.isDocumentUri(this, u)) return true;
            String mime = getContentResolver().getType(u);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) return true;
            Cursor c = null;
            try {
                c = getContentResolver().query(u, new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
                return c != null && c.moveToFirst() && DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(0));
            } finally {
                if (c != null) c.close();
            }
        } catch (Throwable t) {
            return false;   // an ordinary file, or the other app does not tell
        }
    }

    /** Copies a shared folder with all its files and subfolders. Returns where the folder was saved. */
    private String saveFolder(Uri src, File dirT, Uri parentDoc, String folderName, int depth) throws Exception {
        if (cancelled) throw new IOException("Cancelled");
        if (depth > 64) throw new IOException("Folders inside folders are too deep");
        ContentResolver r = getContentResolver();
        File subDir = null;
        Uri subDoc = null;
        String where;
        String clean = ExternalOpenActivity.cleanName(folderName, null);
        if (dirT != null) {
            if (!dirT.isDirectory() || !dirT.canWrite()) throw new IOException("This folder cannot be written to");
            subDir = Util.uniqueFile(dirT, clean);
            if (!subDir.mkdirs() && !subDir.isDirectory()) throw new IOException("Could not create the folder " + clean);
            where = subDir.getAbsolutePath();
        } else {
            subDoc = DocumentsContract.createDocument(r, parentDoc, DocumentsContract.Document.MIME_TYPE_DIR, clean);
            if (subDoc == null) throw new IOException("Could not create the folder " + clean);
            where = "in the folder you chose";
        }
        if ("file".equals(src.getScheme())) {
            File[] kids = new File(src.getPath()).listFiles();
            if (kids == null) {
                lostItems++;
                folderProblem = new IOException("cannot list " + src.getPath());
            } else {
                for (File k : kids) {
                    if (cancelled) throw new IOException("Cancelled");
                    Uri ku = Uri.fromFile(k);
                    try {
                        copyChild(ku, k.getName(), k.isDirectory(), subDir, subDoc, depth);
                    } catch (Exception e) {
                        if (cancelled) throw e;
                        lostItems++;
                        if (folderProblem == null) folderProblem = e;
                        Logger.log("Folder item failed " + ku, e);
                    }
                }
            }
            return where;
        }
        String id = DocumentsContract.isDocumentUri(this, src) ? DocumentsContract.getDocumentId(src)
                : DocumentsContract.getTreeDocumentId(src);
        Uri kidsUri = DocumentsContract.isTreeUri(src)
                ? DocumentsContract.buildChildDocumentsUriUsingTree(src, id)
                : DocumentsContract.buildChildDocumentsUri(src.getAuthority(), id);
        List<String[]> kids = new ArrayList<String[]>();
        Cursor c = null;
        try {
            c = r.query(kidsUri, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            while (c != null && c.moveToNext()) kids.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
        } catch (Throwable t) {
            lostItems++;
            folderProblem = t instanceof Exception ? (Exception) t : new IOException(String.valueOf(t));
            Logger.log("Folder listing failed " + src, t);
        } finally {
            if (c != null) c.close();
        }
        for (String[] k : kids) {
            if (cancelled) throw new IOException("Cancelled");
            Uri ku = DocumentsContract.isTreeUri(src) ? DocumentsContract.buildDocumentUriUsingTree(src, k[0])
                    : DocumentsContract.buildDocumentUri(src.getAuthority(), k[0]);
            try {
                copyChild(ku, k[1] == null ? k[0] : k[1], DocumentsContract.Document.MIME_TYPE_DIR.equals(k[2]), subDir, subDoc, depth);
            } catch (Exception e) {
                if (cancelled) throw e;
                lostItems++;
                if (folderProblem == null) folderProblem = e;
                Logger.log("Folder item failed " + ku, e);
            }
        }
        return where;
    }

    private void copyChild(Uri ku, String name, boolean folder, File subDir, Uri subDoc, int depth) throws Exception {
        if (folder) {
            saveFolder(ku, subDir, subDoc, name, depth + 1);
            return;
        }
        InputStream in = "file".equals(ku.getScheme()) ? new java.io.FileInputStream(ku.getPath())
                : getContentResolver().openInputStream(ku);
        if (in == null) throw new FileNotFoundException(name);
        String clean = ExternalOpenActivity.cleanName(name, null);
        try {
            if (subDir != null) saveToDir(subDir, in, clean);
            else saveToDoc(subDoc, in, clean);
            savedCount++;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private String saveToDoc(Uri parent, InputStream in, String fname) throws Exception {
        ContentResolver r = getContentResolver();
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Util.ext(fname).toLowerCase(Locale.ROOT));
        if (mime == null) mime = "application/octet-stream";
        Uri created = DocumentsContract.createDocument(r, parent, mime, fname);
        if (created == null) throw new IOException("Could not create the file in that folder");
        boolean ok = false;
        OutputStream out = null;
        try {
            out = r.openOutputStream(created);
            if (out == null) throw new IOException("Could not write in that folder");
            copy(in, out);
            out.flush();
            ok = true;
        } finally {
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
        byte[] buf = new byte[256 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (cancelled) throw new IOException("Cancelled");
            out.write(buf, 0, n);
        }
    }

    // ------------------------------------------------------------------ misc

    private void say(String text) {
        DetailLog.toast(DetailLog.FILES, this, text, Toast.LENGTH_LONG).show();
        status.setVisibility(View.VISIBLE);   // errors must still be seen
        status.setText(text);
        status.announceForAccessibility(text);
    }

    @Override
    public void onBackPressed() {
        if (busy) return;   // the saving dialog has its own Cancel button
        if (mode == MODE_FOLDER && dir != null) {
            File parent = dir.getParentFile();
            if (dir.equals(volumeRoot) || parent == null) goBack();
            else showFolder(parent);
            return;
        }
        if (mode == MODE_BOTH) {
            showStorageChoice();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Close without saving?")
                .setMessage("The file will not be saved.")
                .setPositiveButton("Close", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        finish();
                    }
                }))
                .setNegativeButton("Keep choosing", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        KeepAliveService.end(this, keepToken);
        super.onDestroy();
    }

    @Override
    public boolean onMenuItemSelected(int featureId, android.view.MenuItem item) {
        DetailLog.menu(this, item);
        return super.onMenuItemSelected(featureId, item);
    }
}
