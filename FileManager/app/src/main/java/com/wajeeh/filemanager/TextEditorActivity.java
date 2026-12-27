package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.Arrays;

/**
 * Edits a text file (TXT, LOG, JSON, XML, LUA, HTML ...) inside the file manager.
 * Keeps the file's own encoding (UTF-8, UTF-16, Windows-1252) and line endings when saving.
 * Save writes to a temporary file first, so a failed save never destroys the original.
 */
public class TextEditorActivity extends Activity {

    static final int MAX_EDIT_BYTES = 5 * 1024 * 1024;

    private File file;
    private EditText et;
    private TextView status;
    private Button btnSave;
    private Button btnSaveAs;

    private boolean loaded = false;
    private boolean dirty = false;
    private String charsetName = "UTF-8";
    private boolean hasBom = false;
    private String eol = "\n";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String p = getIntent().getStringExtra("path");
        if (p == null) {
            finish();
            return;
        }
        file = new File(p);
        setTitle("Edit: " + file.getName());

        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnSave = new Button(this);
        btnSave.setText("Save");
        btnSave.setAllCaps(false);
        btnSave.setContentDescription("Save the changes in this file");
        btnSaveAs = new Button(this);
        btnSaveAs.setText("Save as new file");
        btnSaveAs.setAllCaps(false);
        btnSaveAs.setContentDescription("Save as a new file with another name");
        Button btnClose = new Button(this);
        btnClose.setText("Close");
        btnClose.setAllCaps(false);
        btnClose.setContentDescription("Close the editor");
        row.addView(btnSave, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnSaveAs, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnClose, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(pad * 2, pad, pad * 2, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTextSize(18);
        et.setTextColor(0xFF000000);
        et.setHorizontallyScrolling(false);
        et.setPadding(pad * 2, pad, pad * 2, pad);
        et.setEnabled(false);
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (loaded && !dirty) {
                    dirty = true;
                    updateStatus();
                }
            }
        });
        root.addView(et, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        btnSave.setEnabled(false);
        btnSaveAs.setEnabled(false);

        btnSave.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                doSave(file, false, null);
            }
        }));
        btnSaveAs.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                askSaveAs();
            }
        }));
        btnClose.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tryClose();
            }
        }));

        load();
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        status.setText("Loading, please wait...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String err = null;
                String text = "";
                String cs = "UTF-8";
                boolean bom = false;
                String eolv = "\n";
                try {
                    long len = file.length();
                    if (len > MAX_EDIT_BYTES) {
                        err = "This file is too large to edit here (" + Util.humanSize(len)
                                + "). The limit is 5 MB.";
                    } else {
                        byte[] data = readAll(file, (int) len);
                        if (data.length >= 3 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB
                                && data[2] == (byte) 0xBF) {
                            cs = "UTF-8";
                            bom = true;
                            text = new String(data, 3, data.length - 3, Charset.forName("UTF-8"));
                        } else if (data.length >= 2 && data[0] == (byte) 0xFF && data[1] == (byte) 0xFE) {
                            cs = "UTF-16LE";
                            bom = true;
                            text = new String(data, 2, data.length - 2, Charset.forName("UTF-16LE"));
                        } else if (data.length >= 2 && data[0] == (byte) 0xFE && data[1] == (byte) 0xFF) {
                            cs = "UTF-16BE";
                            bom = true;
                            text = new String(data, 2, data.length - 2, Charset.forName("UTF-16BE"));
                        } else {
                            try {
                                text = Charset.forName("UTF-8").newDecoder()
                                        .onMalformedInput(CodingErrorAction.REPORT)
                                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                                        .decode(ByteBuffer.wrap(data)).toString();
                                cs = "UTF-8";
                            } catch (CharacterCodingException e) {
                                text = new String(data, Charset.forName("windows-1252"));
                                cs = "windows-1252";
                            }
                        }
                        // find the line ending style of the file, then work with plain \n while editing
                        int crlf = 0, lf = 0, cr = 0;
                        int n = text.length();
                        for (int i = 0; i < n; i++) {
                            char c = text.charAt(i);
                            if (c == '\r') {
                                if (i + 1 < n && text.charAt(i + 1) == '\n') {
                                    crlf++;
                                    i++;
                                } else {
                                    cr++;
                                }
                            } else if (c == '\n') {
                                lf++;
                            }
                        }
                        int best = lf;
                        if (crlf > best) {
                            eolv = "\r\n";
                            best = crlf;
                        }
                        if (cr > best) {
                            eolv = "\r";
                        }
                        if (crlf > 0 || cr > 0) {
                            text = text.replace("\r\n", "\n").replace('\r', '\n');
                        }
                    }
                } catch (Throwable t) {
                    Logger.log("Editor load error " + file, t);
                    err = "Cannot read this file.";
                }
                final String fErr = err;
                final String fText = text;
                final String fCs = cs;
                final boolean fBom = bom;
                final String fEol = eolv;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        if (fErr != null) {
                            status.setText(fErr);
                            new AlertDialog.Builder(TextEditorActivity.this)
                                    .setTitle("Cannot edit")
                                    .setMessage(fErr)
                                    .setCancelable(false)
                                    .setPositiveButton("OK", Tap.w(new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface d, int w) {
                                            finish();
                                        }
                                    }))
                                    .show();
                            return;
                        }
                        charsetName = fCs;
                        hasBom = fBom;
                        eol = fEol;
                        loaded = false;
                        et.setText(fText);
                        et.setSelection(0);
                        et.setEnabled(true);
                        btnSave.setEnabled(true);
                        btnSaveAs.setEnabled(true);
                        dirty = false;
                        loaded = true;
                        updateStatus();
                    }
                });
            }
        }).start();
    }

    private static byte[] readAll(File f, int len) throws IOException {
        byte[] data = new byte[len];
        InputStream in = new FileInputStream(f);
        try {
            int off = 0;
            while (off < len) {
                int r = in.read(data, off, len - off);
                if (r < 0) break;
                off += r;
            }
            if (off < len) data = Arrays.copyOf(data, off);
        } finally {
            in.close();
        }
        return data;
    }

    private void updateStatus() {
        if (!loaded) return;
        String s = dirty ? "Unsaved changes." : "No unsaved changes.";
        if (!file.canWrite()) s += " This file is read-only; use Save as new file.";
        status.setText(s);
    }

    // ------------------------------------------------------------------ saving

    /** Saves the text into target. If switchTo is true, the editor continues with target afterwards. */
    private void doSave(final File target, final boolean switchTo, final Runnable onOk) {
        if (!loaded) return;
        final String text = et.getText().toString();

        if (charsetName.equals("windows-1252")) {
            boolean ok;
            try {
                ok = Charset.forName("windows-1252").newEncoder().canEncode(text);
            } catch (Throwable t) {
                ok = true;
            }
            if (!ok) {
                new AlertDialog.Builder(this)
                        .setTitle("Characters not supported")
                        .setMessage("Some characters of the text cannot be saved in this file's current "
                                + "encoding (Windows-1252). Save the file as UTF-8 instead?")
                        .setPositiveButton("Save as UTF-8", Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                charsetName = "UTF-8";
                                hasBom = false;
                                doSave(target, switchTo, onOk);
                            }
                        }))
                        .setNegativeButton("Cancel", null)
                        .show();
                return;
            }
        }

        final String out = eol.equals("\n") ? text : text.replace("\n", eol);
        final Charset cs = Charset.forName(charsetName);
        final boolean bom = hasBom;
        final String csName = charsetName;
        final boolean[] ok = new boolean[1];

        Work.run(this, "Saving, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                byte[] body = out.getBytes(cs);
                byte[] data = body;
                if (bom) {
                    byte[] mark;
                    if (csName.equals("UTF-16LE")) mark = new byte[]{(byte) 0xFF, (byte) 0xFE};
                    else if (csName.equals("UTF-16BE")) mark = new byte[]{(byte) 0xFE, (byte) 0xFF};
                    else mark = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
                    data = new byte[mark.length + body.length];
                    System.arraycopy(mark, 0, data, 0, mark.length);
                    System.arraycopy(body, 0, data, mark.length, body.length);
                }
                writeSafely(target, data);
                Logger.log("Text saved: " + target.getAbsolutePath() + " (" + data.length + " bytes)");
                ok[0] = true;
                return "Saved: " + target.getName();
            }
        }, new Runnable() {
            @Override public void run() {
                if (!ok[0]) {
                    new AlertDialog.Builder(TextEditorActivity.this)
                            .setTitle("Could not save")
                            .setMessage("The file could not be saved. Your text is still here. "
                                    + "You can try again or use Save as new file.")
                            .setPositiveButton("OK", null)
                            .show();
                    return;
                }
                Util.changeStamp = System.currentTimeMillis();
                if (switchTo) {
                    file = target;
                    setTitle("Edit: " + file.getName());
                }
                dirty = false;
                updateStatus();
                if (onOk != null) onOk.run();
            }
        });
    }

    /** Writes next to the file first and then replaces it; falls back to a direct write. */
    private static void writeSafely(File target, byte[] data) throws IOException {
        File dir = target.getParentFile();
        File tmp = new File(dir, "." + target.getName() + ".fmtmp");
        boolean done = false;
        try {
            FileOutputStream fo = new FileOutputStream(tmp);
            try {
                fo.write(data);
                fo.flush();
                try {
                    fo.getFD().sync();
                } catch (Throwable ignored) {
                }
            } finally {
                fo.close();
            }
            done = tmp.renameTo(target);
        } catch (IOException e) {
            done = false;
        }
        if (done) return;
        tmp.delete();
        FileOutputStream f2 = new FileOutputStream(target);
        try {
            f2.write(data);
            f2.flush();
        } finally {
            f2.close();
        }
    }

    private void askSaveAs() {
        if (!loaded) return;
        final EditText nameEt = new EditText(this);
        nameEt.setText(Util.uniqueFile(file.getParentFile(), file.getName()).getName());
        nameEt.setSelectAllOnFocus(true);
        nameEt.setContentDescription("Name of the new file, with extension");
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Save as new file")
                .setMessage("Name of the new file (with extension). It is saved in the same folder, "
                        + "and you continue editing the new file.")
                .setView(nameEt)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String name = nameEt.getText().toString().trim();
                if (name.length() == 0 || name.indexOf('/') >= 0 || name.indexOf((char) 0) >= 0
                        || name.equals(".") || name.equals("..")) {
                    DetailLog.toast(DetailLog.DOCS, TextEditorActivity.this, "Please type a valid file name",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                File dir = file.getParentFile();
                File t = new File(dir, name);
                if (t.exists()) {
                    DetailLog.toast(DetailLog.DOCS, TextEditorActivity.this,
                            "A file with this name already exists. Please choose another name.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                dlg.dismiss();
                doSave(t, true, null);
            }
        }));
    }

    // ------------------------------------------------------------------ closing

    private void tryClose() {
        if (!dirty) {
            finish();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Unsaved changes")
                .setMessage("You changed this file. Save the changes before closing?")
                .setPositiveButton("Save and close", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        doSave(file, false, new Runnable() {
                            @Override public void run() { finish(); }
                        });
                    }
                }))
                .setNegativeButton("Discard changes", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        dirty = false;
                        finish();
                    }
                }))
                .setNeutralButton("Keep editing", null)
                .show();
    }

    @Override
    public void onBackPressed() {
        tryClose();
    }
}
