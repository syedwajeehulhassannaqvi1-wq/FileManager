package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.Layout;
import android.text.Spannable;
import android.text.style.BackgroundColorSpan;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmpdf.PdfPasswordException;
import com.wajeeh.fmpdf.PdfReader;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Opens PDF files inside the file manager.
 * Pages: the PDF pages as they look (tap a page to see it bigger with zoom).
 * Text: the text of the PDF (readable by screen readers), with search.
 * Password protected PDFs ask for the password. The last page you read is remembered.
 */
public class PdfViewerActivity extends Activity {

    private static final int MODE_PAGES = 0, MODE_TEXT = 1, MODE_ZOOM = 2;

    private File file;           // the PDF that was opened
    private File source;         // the file that is shown (a copy without the password for protected PDFs)
    private android.net.Uri uri;  // a PDF of another app: read directly, never copied (file is only its name)
    private File tempCopy;        // only if the other app gives a stream that cannot be read page by page
    private boolean decrypted = false;
    private PdfRenderer renderer;
    private ParcelFileDescriptor pfd;
    private int pageCount = 0;
    private float[] ratios = new float[0];
    private int pageWidth;
    private final Object lock = new Object();
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private LruCache<Integer, Bitmap> cache;
    private final Set<Integer> pending = new HashSet<Integer>();
    private PageAdapter pageAdapter;

    private Button btnPages, btnText, btnMore;
    private TextView status;
    private TextView textView;
    private ScrollView scroll;
    private ListView lv;
    private LinearLayout zoomBox;
    private ZoomImageView zoomView;

    private int mode = MODE_PAGES;
    private boolean textLoading = false;
    private String extracted = null;
    private boolean hasText = false;
    private int[] pageOffsets = new int[0];
    private Runnable afterText = null;
    private boolean opened = false;
    private int zoomPage = 0;
    private int zoomGeneration = 0;
    private boolean fromExternal = false;   // "Open with": Back offers Save, reading goes on with the screen off
    private android.net.Uri saveUri = null;
    private String keepToken = null;
    private String lastQuery = "";
    private int searchFrom = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String p = getIntent().getStringExtra("path");
        if (p != null) {
            file = new File(p);
        } else if (getIntent().getData() != null) {
            uri = getIntent().getData();
            String nm = getIntent().getStringExtra("name");
            file = new File(nm != null && nm.length() > 0 ? nm : "document.pdf");   // only used for its name
        } else {
            finish();
            return;
        }
        source = file;
        setTitle(file.getName());
        pageWidth = getResources().getDisplayMetrics().widthPixels;
        fromExternal = getIntent().getBooleanExtra(ExternalSave.EXTRA_FROM_EXTERNAL, false);
        if (fromExternal) {
            saveUri = uri != null ? uri : android.net.Uri.fromFile(file);
            keepToken = "pdf:" + System.identityHashCode(this);
            KeepAliveService.begin(this, keepToken, "Reading " + file.getName(), false, PdfViewerActivity.class,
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
        btnPages = new Button(this);
        btnPages.setAllCaps(false);
        btnText = new Button(this);
        btnText.setAllCaps(false);
        btnMore = new Button(this);
        btnMore.setAllCaps(false);
        btnMore.setText("More");
        btnMore.setContentDescription("More options: go to a page, search, copy text, share, zoom");
        row.addView(btnPages, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnMore, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(pad * 2, pad, pad * 2, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout content = new FrameLayout(this);
        lv = new ListView(this);
        lv.setBackgroundColor(0xFFBBBBBB);
        lv.setDividerHeight(pad);
        content.addView(lv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        scroll = new ScrollView(this);
        textView = new TextView(this);
        textView.setTextSize(18);
        textView.setTextColor(0xFF000000);
        textView.setPadding(pad * 2, pad, pad * 2, pad * 2);
        textView.setTextIsSelectable(true);
        scroll.addView(textView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        scroll.setVisibility(View.GONE);
        content.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        zoomBox = new LinearLayout(this);
        zoomBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        Button prev = new Button(this);
        prev.setAllCaps(false);
        prev.setText("Previous page");
        Button next = new Button(this);
        next.setAllCaps(false);
        next.setText("Next page");
        nav.addView(prev, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        nav.addView(next, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        zoomBox.addView(nav, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        zoomView = new ZoomImageView(this);
        zoomBox.addView(zoomView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        zoomBox.setVisibility(View.GONE);
        content.addView(zoomBox, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        int cacheKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        cache = new LruCache<Integer, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(Integer key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };

        btnPages.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setMode(MODE_PAGES);
            }
        });
        btnText.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setMode(MODE_TEXT);
                loadText();
            }
        });
        btnMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showMore();
            }
        });
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (zoomPage <= 0) say("This is the first page");
                else showZoomPage(zoomPage - 1);
            }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (zoomPage >= pageCount - 1) say("This is the last page");
                else showZoomPage(zoomPage + 1);
            }
        });
        zoomView.setListener(new ZoomImageView.Listener() {
            @Override public void onSwipe(int direction) {
                int n = zoomPage + direction;
                if (n >= 0 && n < pageCount) showZoomPage(n);
            }
        });
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                showZoomPage(position);
            }
        });

        openRenderer();
        applyMode();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void say(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
        try {
            status.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ opening

    private float ratioOf(int i) {
        synchronized (lock) {
            PdfRenderer.Page pg = null;
            try {
                if (renderer == null) return 1.4f;
                pg = renderer.openPage(i);
                return pg.getWidth() == 0 ? 1.4f : (float) pg.getHeight() / pg.getWidth();
            } catch (Throwable t) {
                return 1.4f;
            } finally {
                if (pg != null) {
                    try {
                        pg.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private void closeRenderer() {
        synchronized (lock) {
            try {
                if (renderer != null) renderer.close();
            } catch (Throwable ignored) {
            }
            renderer = null;
            try {
                if (pfd != null) pfd.close();
            } catch (Throwable ignored) {
            }
            pfd = null;
        }
    }

    private String resumeKey() {
        if (uri != null) return "pdf|" + uri;
        return "pdf|" + file.getAbsolutePath() + "|" + file.length();
    }

    /** The file to draw the pages from: the other app's file directly, or a file on the device. */
    private ParcelFileDescriptor openSource() throws java.io.IOException {
        if (uri != null && tempCopy == null && !decrypted) {
            ParcelFileDescriptor d = getContentResolver().openFileDescriptor(uri, "r");
            if (d == null) throw new java.io.FileNotFoundException("The other app did not give the file");
            return d;
        }
        return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** Last resort for a stream that cannot be read page by page: a private copy, removed when this screen closes. */
    private boolean makeTempCopy() {
        try {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return false;
            File t = new File(getCacheDir(), "pdf_src_" + System.currentTimeMillis() + ".pdf");
            FileOutputStream fo = new FileOutputStream(t);
            try {
                Util.copyStream(in, fo);
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
                fo.close();
            }
            tempCopy = t;
            source = t;
            return true;
        } catch (Throwable x) {
            Logger.log("PDF temporary copy failed", x);
            return false;
        }
    }

    private PdfReader openForPassword(String password) throws java.io.IOException {
        if (uri != null && tempCopy == null) {
            return PdfReader.open(ExternalSource.readAll(getContentResolver(), uri, MAX_PDF_BYTES), password);
        }
        return PdfReader.open(tempCopy != null ? tempCopy : file, password);
    }

    private PdfReader openForText() throws java.io.IOException {
        if (uri != null && tempCopy == null && !decrypted) {
            return PdfReader.open(ExternalSource.readAll(getContentResolver(), uri, MAX_PDF_BYTES), "");
        }
        return PdfReader.open(source, "");
    }

    private void notHere() {
        say("This is not available for a file opened from another app");
    }

    private static final long MAX_PDF_BYTES = 200L * 1024 * 1024;

    private void openRenderer() {
        try {
            pfd = openSource();
            renderer = new PdfRenderer(pfd);
            pageCount = renderer.getPageCount();
            ratios = new float[pageCount];
            if (pageCount > 0) {
                float first = ratioOf(0);
                if (pageCount <= 40) {
                    for (int i = 0; i < pageCount; i++) ratios[i] = ratioOf(i);
                } else {
                    // a long document: the page sizes are read in the background, so the PDF opens at once
                    Arrays.fill(ratios, first);
                    exec.execute(new Runnable() {
                        @Override public void run() {
                            for (int i = 1; i < pageCount; i++) ratios[i] = ratioOf(i);
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    if (pageAdapter != null) pageAdapter.notifyDataSetChanged();
                                }
                            });
                        }
                    });
                }
            }
            pageAdapter = new PageAdapter();
            lv.setAdapter(pageAdapter);
            opened = true;
            Logger.log("PDF opened: " + file.getAbsolutePath() + " pages=" + pageCount);
            long saved = PlayerPrefs.getResume(this, resumeKey());
            if (saved > 0 && saved < pageCount) {
                final int p = (int) saved;
                lv.post(new Runnable() {
                    @Override public void run() {
                        lv.setSelection(p);
                    }
                });
                Toast.makeText(this, "Continuing from page " + (p + 1), Toast.LENGTH_SHORT).show();
            }
        } catch (SecurityException e) {
            Logger.log("PDF password protected: " + file, e);
            closeRenderer();
            askPassword(false);
        } catch (Throwable t) {
            Logger.log("PDF open error: " + file, t);
            closeRenderer();
            if (uri != null && tempCopy == null && !decrypted && makeTempCopy()) {
                openRenderer();
                return;
            }
            opened = false;
            status.setText("The pages of this PDF cannot be shown. Trying to read its text instead.");
            setMode(MODE_TEXT);
            loadText();
        }
    }

    // ------------------------------------------------------------------ password

    private void askPassword(boolean wrong) {
        status.setText("This PDF is protected with a password.");
        FileOps.prompt(this, wrong ? "Wrong password, try again" : "This PDF needs a password", "Password", "", true,
                new FileOps.Input() {
                    @Override public void ok(String text) {
                        decryptAndOpen(text);
                    }
                }, new Runnable() {
                    @Override public void run() {
                        status.setText("This PDF is protected with a password. Open it again to type the password.");
                    }
                });
    }

    private void decryptAndOpen(final String password) {
        status.setText("Opening, please wait...");
        new Thread(new Runnable() {
            @Override public void run() {
                final File[] tmp = new File[1];
                final boolean[] wrong = new boolean[1];
                try {
                    // our own PDF library: checks the password and writes a copy without protection
                    PdfReader doc = openForPassword(password);
                    try {
                        File t = new File(getCacheDir(), "pdf_open_" + System.currentTimeMillis() + ".pdf");
                        doc.saveUnprotectedCopy(t);
                        tmp[0] = t;
                    } finally {
                        doc.close();
                    }
                } catch (PdfPasswordException e) {
                    wrong[0] = true;
                } catch (Throwable t) {
                    Logger.log("PDF decrypt error: " + file, t);
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (wrong[0]) {
                            askPassword(true);
                        } else if (tmp[0] != null) {
                            source = tmp[0];
                            decrypted = true;
                            openRenderer();
                            applyMode();
                        } else {
                            status.setText("This protected PDF could not be opened.");
                        }
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ modes

    private void setMode(int m) {
        mode = m;
        applyMode();
    }

    private void applyMode() {
        btnPages.setText(mode == MODE_PAGES ? "Pages (showing)" : "Pages");
        btnText.setText(mode == MODE_TEXT ? "Text (showing)" : "Text");
        lv.setVisibility(mode == MODE_PAGES ? View.VISIBLE : View.GONE);
        scroll.setVisibility(mode == MODE_TEXT ? View.VISIBLE : View.GONE);
        zoomBox.setVisibility(mode == MODE_ZOOM ? View.VISIBLE : View.GONE);
        if (mode == MODE_PAGES) {
            if (opened) status.setText(pageCount + (pageCount == 1 ? " page" : " pages") + ". Tap a page to see it bigger.");
        } else if (mode == MODE_TEXT) {
            if (extracted != null) status.setText(pageCount + (pageCount == 1 ? " page" : " pages") + ", text view");
        }
    }

    @Override
    public void onBackPressed() {
        if (mode == MODE_ZOOM) {
            int page = zoomPage;
            setMode(MODE_PAGES);
            lv.setSelection(page);
        } else if (fromExternal && saveUri != null) {
            // a PDF of another app: offer to save a copy (the original, even if it is password protected)
            ExternalSave.askOnExit(this, saveUri, file.getName(), new Runnable() {
                @Override public void run() {
                    fromExternal = false;
                    finish();
                }
            });
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ pages

    private class PageAdapter extends BaseAdapter {
        @Override public int getCount() { return pageCount; }
        @Override public Object getItem(int i) { return null; }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            ImageView iv = (convert instanceof ImageView) ? (ImageView) convert : new ImageView(PdfViewerActivity.this);
            int h = Math.max(1, (int) (pageWidth * ratios[pos]));
            iv.setLayoutParams(new AbsListView.LayoutParams(pageWidth, h));
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setBackgroundColor(Color.WHITE);
            iv.setContentDescription("Page " + (pos + 1) + " of " + pageCount + ". Double tap to see it bigger with zoom");
            Bitmap b = cache.get(pos);
            if (b != null) {
                iv.setImageBitmap(b);
            } else {
                iv.setImageDrawable(null);
                requestPage(pos);
            }
            return iv;
        }
    }

    private void requestPage(final int pos) {
        if (pending.contains(pos)) return;
        pending.add(pos);
        try {
            exec.execute(new Runnable() {
                @Override
                public void run() {
                    final Bitmap bm = renderBitmap(pos, pageWidth);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pending.remove(pos);
                            if (bm != null) {
                                cache.put(pos, bm);
                                if (pageAdapter != null) pageAdapter.notifyDataSetChanged();
                            }
                        }
                    });
                }
            });
        } catch (Throwable t) {
            pending.remove(pos);
        }
    }

    /** Draws one page, widthPx wide. If memory is short, a smaller picture is made. */
    private Bitmap renderBitmap(int pos, int widthPx) {
        synchronized (lock) {
            PdfRenderer.Page pg = null;
            try {
                if (renderer == null) return null;
                pg = renderer.openPage(pos);
                float ratio = pg.getWidth() == 0 ? 1.4f : (float) pg.getHeight() / pg.getWidth();
                int w = widthPx;
                for (int attempt = 0; attempt < 3; attempt++) {
                    try {
                        int h = Math.max(1, (int) (w * ratio));
                        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        bm.eraseColor(Color.WHITE);
                        pg.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        return bm;
                    } catch (OutOfMemoryError e) {
                        w = w * 2 / 3;
                    }
                }
                return null;
            } catch (Throwable t) {
                Logger.log("PDF render error page " + pos, t);
                return null;
            } finally {
                if (pg != null) {
                    try {
                        pg.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ one page bigger, with zoom

    private void showZoomPage(final int pos) {
        if (!opened || pos < 0 || pos >= pageCount) return;
        zoomPage = pos;
        mode = MODE_ZOOM;
        applyMode();
        final String desc = "Page " + (pos + 1) + " of " + pageCount;
        status.setText(desc + ", zoom view. Pinch or double tap to zoom. Use Previous page and Next page.");
        zoomView.setContentDescription(desc);
        final int gen = ++zoomGeneration;
        final int width = Math.min(2600, (int) (pageWidth * 2.5f));
        try {
            exec.execute(new Runnable() {
                @Override public void run() {
                    final Bitmap b = renderBitmap(pos, width);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (gen != zoomGeneration || mode != MODE_ZOOM || isFinishing()) return;
                            if (b != null) zoomView.setBitmap(b);
                            else status.setText(desc + " could not be drawn.");
                        }
                    });
                }
            });
        } catch (Throwable t) {
            status.setText(desc + " could not be drawn.");
        }
    }

    // ------------------------------------------------------------------ text

    private void loadText() {
        if (extracted != null) {
            runAfterText();
            return;
        }
        if (textLoading) return;
        textLoading = true;
        status.setText("Extracting text, please wait...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String result = null;
                int[] offsets = new int[0];
                try {
                    PdfReader doc = openForText();
                    try {
                        int n = doc.pageCount();
                        offsets = new int[n];
                        StringBuilder sb = new StringBuilder();
                        for (int i = 1; i <= n; i++) {
                            offsets[i - 1] = sb.length();
                            sb.append("Page ").append(i).append("\n");
                            sb.append(doc.pageText(i - 1).trim()).append("\n\n");
                            if (i % 5 == 0) {
                                final int done = i;
                                final int total = n;
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        if (mode == MODE_TEXT) status.setText("Extracting text: page " + done + " of " + total);
                                    }
                                });
                            }
                        }
                        result = sb.toString();
                    } finally {
                        doc.close();
                    }
                } catch (Throwable t) {
                    Logger.log("PDF text extraction error: " + file, t);
                }
                final String r = result;
                final int[] off = offsets;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        textLoading = false;
                        if (r == null) {
                            textView.setText("Could not read the text of this PDF (it may be protected or damaged).");
                            status.setText("Text not available");
                            afterText = null;
                        } else {
                            hasText = r.replaceAll("Page \\d+\\s*", "").trim().length() > 0;
                            extracted = r;
                            pageOffsets = off;
                            textView.setText(hasText ? r
                                    : "No text found in this PDF. It may be made of scanned pictures. "
                                    + "Use Pages to look at it, or an app that can read text from pictures (OCR).",
                                    TextView.BufferType.SPANNABLE);
                            applyMode();
                            runAfterText();
                        }
                    }
                });
            }
        }).start();
    }

    private void runAfterText() {
        Runnable r = afterText;
        afterText = null;
        if (r != null) r.run();
    }

    /** Runs r when the text is ready (the text is read first if that has not been done yet). */
    private void withText(Runnable r) {
        if (extracted != null) {
            r.run();
            return;
        }
        afterText = r;
        setMode(MODE_TEXT);
        loadText();
    }

    private void scrollToOffset(final int offset) {
        textView.post(new Runnable() {
            @Override public void run() {
                Layout lay = textView.getLayout();
                if (lay == null) return;
                int line = lay.getLineForOffset(Math.max(0, Math.min(offset, textView.length())));
                scroll.smoothScrollTo(0, Math.max(0, lay.getLineTop(line) - dp(40)));
            }
        });
    }

    private int pageAt(int offset) {
        int page = 1;
        for (int i = 0; i < pageOffsets.length; i++) {
            if (pageOffsets[i] <= offset) page = i + 1;
            else break;
        }
        return page;
    }

    private static int indexOfIgnoreCase(String t, String q, int from) {
        int last = t.length() - q.length();
        for (int i = Math.max(0, from); i <= last; i++) {
            if (t.regionMatches(true, i, q, 0, q.length())) return i;
        }
        return -1;
    }

    private void doSearch() {
        FileOps.prompt(this, "Search the text", "Word or phrase", lastQuery, false, new FileOps.Input() {
            @Override public void ok(String text) {
                final String q = text.trim();
                if (q.length() == 0) return;
                lastQuery = q;
                searchFrom = 0;
                withText(new Runnable() {
                    @Override public void run() {
                        setMode(MODE_TEXT);
                        findNext();
                    }
                });
            }
        }, null);
    }

    private void findNext() {
        if (extracted == null || !hasText) {
            say("There is no text to search in this PDF");
            return;
        }
        if (lastQuery.length() == 0) {
            doSearch();
            return;
        }
        setMode(MODE_TEXT);
        int i = indexOfIgnoreCase(extracted, lastQuery, searchFrom);
        boolean wrapped = false;
        if (i < 0 && searchFrom > 0) {
            i = indexOfIgnoreCase(extracted, lastQuery, 0);
            wrapped = true;
        }
        if (i < 0) {
            say("\"" + lastQuery + "\" was not found");
            return;
        }
        searchFrom = i + Math.max(1, lastQuery.length());
        CharSequence cs = textView.getText();
        if (cs instanceof Spannable) {
            Spannable sp = (Spannable) cs;
            for (BackgroundColorSpan s : sp.getSpans(0, sp.length(), BackgroundColorSpan.class)) sp.removeSpan(s);
            sp.setSpan(new BackgroundColorSpan(0xFFFFEB3B), i, Math.min(sp.length(), i + lastQuery.length()),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        scrollToOffset(i);
        say((wrapped ? "Back at the start. " : "") + "Found on page " + pageAt(i)
                + ". Use More, Find next, for the next place.");
    }

    // ------------------------------------------------------------------ More

    private void showMore() {
        final String[] labels = {
                "Go to a page",
                "Search the text",
                "Find next",
                "See a page bigger with zoom",
                "Copy all the text",
                "Save the text as a .txt file",
                "Share this PDF",
                "Open with another app",
                "File actions (rename, copy, delete ...)",
                "Properties"};
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: goToPageDialog(); break;
                            case 1: doSearch(); break;
                            case 2: findNextFromMenu(); break;
                            case 3: showZoomPage(Math.max(0, Math.min(pageCount - 1, currentPage()))); break;
                            case 4: copyText(); break;
                            case 5: saveText(); break;
                            case 6:
                                if (uri != null) { notHere(); break; }
                                Util.share(PdfViewerActivity.this, file);
                                break;
                            case 7:
                                if (uri != null) { notHere(); break; }
                                Util.openExternal(PdfViewerActivity.this, file);
                                break;
                            case 8:
                                if (uri != null) { notHere(); break; }
                                ItemActions.showMore(PdfViewerActivity.this, file, new Runnable() {
                                    @Override public void run() {
                                        if (!file.exists()) finish();
                                    }
                                });
                                break;
                            default: showProperties(); break;
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    /** The page that is on the screen now. */
    private int currentPage() {
        if (mode == MODE_ZOOM) return zoomPage;
        if (mode == MODE_TEXT && extracted != null && textView.getLayout() != null) {
            int line = textView.getLayout().getLineForVertical(scroll.getScrollY() + dp(40));
            return pageAt(textView.getLayout().getLineStart(line)) - 1;
        }
        return lv.getFirstVisiblePosition();
    }

    private void findNextFromMenu() {
        if (lastQuery.length() == 0) doSearch();
        else withText(new Runnable() {
            @Override public void run() {
                findNext();
            }
        });
    }

    private void goToPageDialog() {
        if (pageCount <= 0 && pageOffsets.length == 0) {
            say("There are no pages to go to");
            return;
        }
        final int total = Math.max(pageCount, pageOffsets.length);
        FileOps.prompt(this, "Go to a page", "Page number from 1 to " + total, "", false, new FileOps.Input() {
            @Override public void ok(String text) {
                int n;
                try {
                    n = Integer.parseInt(text.trim());
                } catch (NumberFormatException e) {
                    n = -1;
                }
                if (n < 1 || n > total) {
                    say("Please type a page number from 1 to " + total);
                    return;
                }
                goToPage(n);
            }
        }, null);
    }

    private void goToPage(final int n) {
        if (mode == MODE_ZOOM) {
            showZoomPage(n - 1);
        } else if (mode == MODE_TEXT) {
            withText(new Runnable() {
                @Override public void run() {
                    if (n - 1 < pageOffsets.length) scrollToOffset(pageOffsets[n - 1]);
                    say("Page " + n);
                }
            });
        } else {
            lv.setSelection(n - 1);
            say("Page " + n);
        }
    }

    private void copyText() {
        withText(new Runnable() {
            @Override public void run() {
                if (!hasText) {
                    say("There is no text in this PDF");
                } else if (extracted.length() > 400000) {
                    say("The text is too long to copy. Use Save the text as a .txt file.");
                } else {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("PDF text", extracted));
                        say("The text of the PDF is copied");
                    } catch (Throwable t) {
                        say("The text could not be copied");
                    }
                }
            }
        });
    }

    private void saveText() {
        if (uri != null) {
            notHere();
            return;
        }
        withText(new Runnable() {
            @Override public void run() {
                if (!hasText) {
                    say("There is no text in this PDF");
                    return;
                }
                new Thread(new Runnable() {
                    @Override public void run() {
                        String msg;
                        try {
                            String base = file.getName();
                            int dot = base.lastIndexOf('.');
                            if (dot > 0) base = base.substring(0, dot);
                            File dir = file.getParentFile();
                            File out = Util.uniqueFile(dir, base + ".txt");
                            FileOutputStream fo = new FileOutputStream(out);
                            try {
                                fo.write(extracted.getBytes("UTF-8"));
                            } finally {
                                fo.close();
                            }
                            Util.changeStamp = System.currentTimeMillis();
                            Util.scanPath(PdfViewerActivity.this, out.getAbsolutePath());
                            msg = "Saved: " + out.getName() + " in the same folder";
                        } catch (Throwable t) {
                            Logger.log("Save PDF text error", t);
                            msg = "The text could not be saved here";
                        }
                        final String m = msg;
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                say(m);
                            }
                        });
                    }
                }).start();
            }
        });
    }

    private void showProperties() {
        StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(file.getName()).append("\n");
        if (uri == null) sb.append("Folder: ").append(file.getParent()).append("\n");
        long sz = uri != null ? ExternalSource.sizeOf(getContentResolver(), uri) : file.length();
        if (sz >= 0) sb.append("Size: ").append(Util.humanSize(sz)).append("\n");
        sb.append("Pages: ").append(opened ? String.valueOf(pageCount) : "unknown").append("\n");
        sb.append("Password protected: ").append(decrypted ? "yes (opened with the password)" : "no");
        new AlertDialog.Builder(this).setTitle("Properties").setMessage(sb.toString())
                .setPositiveButton("Close", null).show();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onPause() {
        super.onPause();
        if (opened && pageCount > 0) {
            int p = mode == MODE_ZOOM ? zoomPage : (mode == MODE_PAGES ? lv.getFirstVisiblePosition() : currentPage());
            PlayerPrefs.setResume(this, resumeKey(), p > 0 ? p : 0);   // the last page you read is remembered
        }
    }

    @Override
    protected void onDestroy() {
        if (keepToken != null) KeepAliveService.end(this, keepToken);
        zoomGeneration++;
        exec.shutdownNow();
        closeRenderer();
        if (decrypted && source != null && !source.equals(file)) source.delete();
        if (tempCopy != null) tempCopy.delete();
        super.onDestroy();
    }
}
