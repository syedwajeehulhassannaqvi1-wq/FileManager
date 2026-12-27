package com.wajeeh.filemanager;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.Arrays;
import java.util.Locale;

/**
 * Opens TXT files inside the file manager.
 * "Full text" (default): the whole text in front of you.
 * "Lines": the same text, one line per list item.
 */
public class TextViewerActivity extends Activity {

    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final int MAX_FULL_CHARS = 1000000;

    private File file;                    // a file on the device (null when opened from another app)
    private android.net.Uri uri;          // a file of another app: read directly, never copied
    private String shownName;
    private Button btnFull;
    private Button btnLines;
    private Button btnEdit;
    private long seenModified = -1;
    private long seenLen = -1;
    private TextView status;
    private TextView fullView;
    private ScrollView scroll;
    private ListView lv;

    private boolean loaded = false;
    private boolean linesMode = false;
    private String text = "";
    private String[] lines = new String[0];
    private String note = "";
    private boolean linesAdapterSet = false;

    private boolean fromExternal = false;   // "Open with": Back offers Save, reading goes on with the screen off
    private android.net.Uri saveUri = null;
    private String keepToken = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String p = getIntent().getStringExtra("path");
        if (p != null) {
            file = new File(p);
            shownName = file.getName();
        } else if (getIntent().getData() != null) {
            uri = getIntent().getData();
            shownName = getIntent().getStringExtra("name");
            if (shownName == null || shownName.length() == 0) shownName = "Text";
        } else {
            finish();
            return;
        }
        setTitle(shownName);
        fromExternal = getIntent().getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false);
        if (fromExternal) {
            saveUri = uri != null ? uri : android.net.Uri.fromFile(file);
            keepToken = "text:" + System.identityHashCode(this);
            KeepAliveService.begin(this, keepToken, "Reading " + shownName, false, TextViewerActivity.class,
                    new Runnable() {
                        @Override public void run() {
                            fromExternal = false;   // stopped from the notification: no Save question
                            finish();
                        }
                    });
            KeepAliveService.askNotificationPermission(this);
        }

        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnFull = new Button(this);
        btnFull.setAllCaps(false);
        btnLines = new Button(this);
        btnLines.setAllCaps(false);
        row.addView(btnFull, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnLines, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        // Edit: opens this file in the built-in text editor (not for temporary copies of files from other apps)
        btnEdit = new Button(this);
        btnEdit.setText("Edit");
        btnEdit.setAllCaps(false);
        btnEdit.setContentDescription("Edit this file in the text editor");
        boolean tempCopy = file == null || file.getAbsolutePath().startsWith(getCacheDir().getAbsolutePath());
        if (!tempCopy) {
            row.addView(btnEdit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(pad * 2, pad, pad * 2, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout content = new FrameLayout(this);
        scroll = new ScrollView(this);
        fullView = new TextView(this);
        fullView.setTextSize(18);
        fullView.setTextColor(0xFF000000);
        fullView.setPadding(pad * 2, pad, pad * 2, pad * 2);
        fullView.setTextIsSelectable(true);
        scroll.addView(fullView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        lv = new ListView(this);
        lv.setVisibility(View.GONE);
        content.addView(lv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        btnFull.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                linesMode = false;
                applyMode();
            }
        }));
        btnLines.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                linesMode = true;
                applyMode();
            }
        }));
        btnEdit.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Util.openEditor(TextViewerActivity.this, file);
            }
        }));

        applyMode();
        load();
    }

    /** Back: a file of another app (txt, Word, OpenDocument ...) can be saved before the screen closes. */
    @Override
    public void onBackPressed() {
        if (fromExternal && saveUri != null) {
            ExternalSave.askOnExit(this, saveUri, shownName, new Runnable() {
                @Override public void run() {
                    fromExternal = false;
                    finish();
                }
            });
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (keepToken != null) KeepAliveService.end(this, keepToken);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // the file was changed in the editor: show the new text
        if (file != null && loaded && (file.lastModified() != seenModified || file.length() != seenLen)) load();
    }

    private void load() {
        if (file != null) {
            seenModified = file.lastModified();
            seenLen = file.length();
        }
        status.setText("Loading, please wait...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String s = "";
                String n = "";
                String[] ls = new String[0];
                try {
                    boolean truncated;
                    if (uri != null) {
                        boolean[] tr = new boolean[1];
                        s = readUri(tr);
                        truncated = tr[0];
                    } else {
                    long len = file.length();
                    truncated = len > MAX_BYTES;
                    int toRead = (int) Math.min(len, (long) MAX_BYTES);
                    byte[] data = new byte[toRead];
                    InputStream in = new FileInputStream(file);
                    try {
                        int off = 0;
                        while (off < toRead) {
                            int r = in.read(data, off, toRead - off);
                            if (r < 0) break;
                            off += r;
                        }
                        if (off < toRead) data = Arrays.copyOf(data, off);
                    } finally {
                        in.close();
                    }
                    s = decode(data, truncated);
                    }
                    ls = s.split("\r\n|\n|\r", -1);
                    if (ls.length > 1 && ls[ls.length - 1].length() == 0) {
                        ls = Arrays.copyOf(ls, ls.length - 1);
                    }
                    if (truncated) n = " Large file: only the first 20 MB is loaded.";
                } catch (Throwable t) {
                    Logger.log("Text load error " + file, t);
                    n = "Cannot read this file.";
                }
                final String fs = s;
                final String fn = n;
                final String[] fl = ls;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        text = fs;
                        lines = fl;
                        note = fn;
                        loaded = true;
                        linesAdapterSet = false;
                        if (fs.length() > MAX_FULL_CHARS) {
                            fullView.setText(fs.substring(0, MAX_FULL_CHARS));
                            note += " Full text shows only the first 1,000,000 characters; use Lines to see everything.";
                        } else {
                            fullView.setText(fs);
                        }
                        applyMode();
                    }
                });
            }
        }).start();
    }

    /** Reads a file of another app straight from its address (Word / OpenDocument files as text). */
    private String readUri(boolean[] truncated) throws Exception {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new java.io.FileNotFoundException("The other app did not give the file");
        try {
            String e = Util.ext(shownName).toLowerCase(Locale.ROOT);
            if (e.equals("docx") || e.equals("odt")) return DocConverter.readText(in, e);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int total = 0;
            while (total < MAX_BYTES) {
                int r = in.read(buf, 0, Math.min(buf.length, MAX_BYTES - total));
                if (r < 0) break;
                bo.write(buf, 0, r);
                total += r;
            }
            truncated[0] = total >= MAX_BYTES && in.read() >= 0;
            return decode(bo.toByteArray(), truncated[0]);
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String decode(byte[] b, boolean truncated) throws Exception {
        if (b.length >= 3 && b[0] == (byte) 0xEF && b[1] == (byte) 0xBB && b[2] == (byte) 0xBF) {
            return new String(b, 3, b.length - 3, Charset.forName("UTF-8"));
        }
        if (b.length >= 2 && b[0] == (byte) 0xFF && b[1] == (byte) 0xFE) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16LE"));
        }
        if (b.length >= 2 && b[0] == (byte) 0xFE && b[1] == (byte) 0xFF) {
            return new String(b, 2, b.length - 2, Charset.forName("UTF-16BE"));
        }
        if (truncated) return new String(b, Charset.forName("UTF-8"));
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, Charset.forName("windows-1252"));
        }
    }

    private void applyMode() {
        btnFull.setText(linesMode ? "Full text" : "Full text (showing)");
        btnLines.setText(linesMode ? "Lines (showing)" : "Lines");
        if (linesMode) {
            scroll.setVisibility(View.GONE);
            lv.setVisibility(View.VISIBLE);
            if (loaded && !linesAdapterSet) {
                String[] display = new String[lines.length];
                for (int i = 0; i < lines.length; i++) {
                    display[i] = lines[i].trim().length() == 0 ? "(empty line)" : lines[i];
                }
                lv.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, display));
                linesAdapterSet = true;
            }
        } else {
            lv.setVisibility(View.GONE);
            scroll.setVisibility(View.VISIBLE);
        }
        if (loaded) {
            String info = lines.length + (lines.length == 1 ? " line" : " lines")
                    + ", " + text.length() + " characters.";
            status.setText(info + note);
        }
    }
}
