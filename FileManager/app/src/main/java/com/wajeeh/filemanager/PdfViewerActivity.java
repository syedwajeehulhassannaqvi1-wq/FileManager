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
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmpdf.ArabicOcr;
import com.wajeeh.fmpdf.NastaliqOcr;
import com.wajeeh.fmpdf.PageImage;
import com.wajeeh.fmpdf.Ocr;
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
    private ListView textList;               // one row for every page: only the rows on screen are laid out
    private BaseAdapter textAdapter;
    private int hitStart = -1, hitLength = 0;
    private ListView lv;
    private LinearLayout zoomBox;
    private ZoomImageView zoomView;

    private int mode = MODE_PAGES;
    private boolean textLoading = false;
    private String extracted = null;
    private boolean hasText = false;
    private volatile boolean hasAnyText = false;
    private int[] pageOffsets = new int[0];
    private Runnable afterText = null;
    // pages already read, shown while the others are still being read (used only on the UI thread)
    private final java.util.List<String> readPages = new java.util.ArrayList<String>();
    private String progress = "";
    // the OCR progress panel: shown above the pages or the text, only when a page needs OCR
    private LinearLayout ocrBox;
    private TextView ocrTitle, ocrCounts, ocrLog;
    private android.widget.ProgressBar ocrBar;
    private android.widget.ScrollView ocrScroll;
    private OcrProgress ocrProgress;   // used only on the UI thread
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
        removeOldCopies();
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

        buildOcrPanel(root, pad);

        FrameLayout content = new FrameLayout(this);
        lv = new ListView(this);
        lv.setBackgroundColor(0xFFBBBBBB);
        lv.setDividerHeight(pad);
        content.addView(lv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        textList = new ListView(this);
        textList.setDividerHeight(0);
        textList.setVisibility(View.GONE);
        textAdapter = new TextAdapter();
        textList.setAdapter(textAdapter);
        content.addView(textList, new FrameLayout.LayoutParams(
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

    /** Same for every screen of this run of the app, different after the app was killed. */
    private static final String COPY_PREFIX = "pdf_" + android.os.Process.myPid() + "_";

    /** Removes copies left behind when the app was killed before it could delete them. */
    private void removeOldCopies() {
        File[] files = getCacheDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("pdf_") && n.endsWith(".pdf") && !n.startsWith(COPY_PREFIX)) f.delete();
        }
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

    /** Measures a few pages, then queues the next few, so pages can be drawn in between. */
    private void measureLater(final int from) {
        try {
            exec.execute(new Runnable() {
                @Override public void run() {
                    final int to = Math.min(pageCount, from + 20);
                    for (int i = from; i < to; i++) ratios[i] = ratioOf(i);
                    if (to < pageCount) {
                        measureLater(to);
                        return;
                    }
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (pageAdapter != null) pageAdapter.notifyDataSetChanged();
                        }
                    });
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // the screen was closed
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
            File t = new File(getCacheDir(), COPY_PREFIX + "src_" + System.currentTimeMillis() + ".pdf");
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
                    measureLater(1);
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
                        File t = new File(getCacheDir(), COPY_PREFIX + "open_" + System.currentTimeMillis() + ".pdf");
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
                        if (isFinishing() || isDestroyed()) {
                            if (tmp[0] != null) tmp[0].delete();
                            return;
                        }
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
        textList.setVisibility(mode == MODE_TEXT ? View.VISIBLE : View.GONE);
        zoomBox.setVisibility(mode == MODE_ZOOM ? View.VISIBLE : View.GONE);
        if (mode == MODE_PAGES) {
            if (opened) status.setText(pageCount + (pageCount == 1 ? " page" : " pages") + ". Tap a page to see it bigger.");
        } else if (mode == MODE_TEXT) {
            if (extracted != null) status.setText(pageCount + (pageCount == 1 ? " page" : " pages") + ", text view");
            else if (textLoading && progress.length() > 0) status.setText(progress);
        }
    }

    /** Turning the phone: keep the document open (no second password question), only draw again. */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        int width = getResources().getDisplayMetrics().widthPixels;
        if (width == pageWidth) return;
        int first = lv.getFirstVisiblePosition();
        pageWidth = width;
        cache.evictAll();
        if (pageAdapter != null) pageAdapter.notifyDataSetChanged();
        lv.setSelection(first);
        if (mode == MODE_ZOOM) showZoomPage(zoomPage);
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
        final int width = pageWidth;
        try {
            exec.execute(new Runnable() {
                @Override
                public void run() {
                    final Bitmap bm = renderBitmap(pos, width);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pending.remove(pos);
                            if (width != pageWidth) {
                                if (pageAdapter != null) pageAdapter.notifyDataSetChanged();
                                return;
                            }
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
                // very tall pages: keep the picture small enough for the screen and for the page cache
                long maxBytes = 48L * 1024 * 1024;
                if (widthPx <= pageWidth) maxBytes = Math.min(maxBytes, cache.maxSize() * 1024L / 2);
                int w = Math.max(1, Math.min(widthPx, (int) Math.sqrt(maxBytes / 4.0 / Math.max(0.01f, ratio))));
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
                        boolean found = false;
                        Ocr ocr = null;
                        boolean ocrUsed = false;
                        // what happened to the pages read before the first one that needed OCR
                        final java.util.List<Integer> earlier = new java.util.ArrayList<Integer>();
                        for (int i = 1; i <= n && !isDestroyed(); i++) {
                            offsets[i - 1] = sb.length();
                            sb.append("【Page ").append(i).append("】\n");
                            String pageText = doc.pageText(i - 1).trim();
                            int outcome = pageText.length() > 0 ? OcrProgress.HAD_TEXT : OcrProgress.NOTHING_FOUND;
                            if (pageText.length() == 0 && opened) {
                                if (!ocrUsed) {
                                    ocrUsed = true;
                                    startOcrPanel(n, new java.util.ArrayList<Integer>(earlier));
                                }
                                showOcrReading(i);
                                if (ocr == null) ocr = createOcr();
                                pageText = readPicture(ocr, i - 1);
                                if (pageText.length() > 0) outcome = OcrProgress.OCR_DONE;
                                if (pageText.length() > 0) pageText = "(Read by OCR, may have mistakes)\n" + pageText;
                            }
                            if (pageText.length() > 0) found = true;
                            if (ocrUsed) showOcrPageFinished(outcome);
                            else earlier.add(outcome);
                            sb.append(pageText).append("\n\n");
                            // show this page now; a closed screen stops the loop above
                            final String block = sb.substring(offsets[i - 1]).trim();
                            final String done = "Done: page " + i + " of " + n + " (" + (i * 100 / n) + "%)";
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    readPages.add(block);
                                    textAdapter.notifyDataSetChanged();
                                }
                            });
                            showProgress(done);
                        }
                        result = sb.toString();
                        hasAnyText = found;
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
                        progress = "";
                        endOcrPanel(r != null);
                        readPages.clear();
                        if (r == null) {
                            textAdapter.notifyDataSetChanged();
                            status.setText("Could not read the text of this PDF (it may be protected or damaged).");
                            afterText = null;
                        } else {
                            hasText = hasAnyText;
                            extracted = r;
                            pageOffsets = off;
                            textAdapter.notifyDataSetChanged();
                            applyMode();
                            runAfterText();
                        }
                    }
                });
            }
        }).start();
    }

    /** Called from the reading thread. */
    private void showProgress(final String text) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                progress = text;
                if (mode == MODE_TEXT) status.setText(text);
            }
        });
    }

    // ------------------------------------------------------------------ OCR progress panel

    private void buildOcrPanel(LinearLayout root, int pad) {
        ocrBox = new LinearLayout(this);
        ocrBox.setOrientation(LinearLayout.VERTICAL);
        ocrBox.setPadding(pad * 2, 0, pad * 2, pad);
        ocrBox.setVisibility(View.GONE);
        ocrTitle = new TextView(this);
        ocrTitle.setTextSize(16);
        ocrTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        ocrBox.addView(ocrTitle);
        ocrBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ocrBox.addView(ocrBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        ocrCounts = new TextView(this);
        ocrCounts.setTextSize(14);
        ocrBox.addView(ocrCounts);
        ocrLog = new TextView(this);   // one line for every finished page, the newest at the bottom
        ocrLog.setTextSize(14);
        ocrScroll = new android.widget.ScrollView(this);
        ocrScroll.addView(ocrLog);
        ocrBox.addView(ocrScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(76)));
        View.OnClickListener hide = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!textLoading) ocrBox.setVisibility(View.GONE);   // stays while OCR is running
            }
        };
        ocrTitle.setOnClickListener(hide);
        ocrCounts.setOnClickListener(hide);
        root.addView(ocrBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    /** Called from the reading thread when the first page needs OCR. */
    private void startOcrPanel(final int total, final java.util.List<Integer> earlier) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                ocrProgress = new OcrProgress(total);
                ocrBar.setMax(total);
                ocrLog.setText("");
                for (int result : earlier) addOcrLine(ocrProgress.pageFinished(result));
                updateOcrCounts();
                ocrBox.setVisibility(View.VISIBLE);
            }
        });
    }

    /** Called from the reading thread. */
    private void showOcrReading(final int page) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (ocrProgress != null) ocrTitle.setText(ocrProgress.reading(page));
            }
        });
    }

    /** Called from the reading thread after every page. */
    private void showOcrPageFinished(final int result) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (ocrProgress == null) return;
                String line = ocrProgress.pageFinished(result);
                addOcrLine(line);
                updateOcrCounts();
                ocrBox.announceForAccessibility(line.substring(2));   // without the tick mark
            }
        });
    }

    private void addOcrLine(String line) {
        ocrLog.append(ocrLog.length() == 0 ? line : "\n" + line);
        ocrScroll.post(new Runnable() {
            @Override public void run() {
                ocrScroll.scrollTo(0, Math.max(0, ocrLog.getHeight() - ocrScroll.getHeight()));
            }
        });
    }

    private void updateOcrCounts() {
        ocrBar.setProgress(ocrProgress.finished());
        ocrCounts.setText(ocrProgress.counts());
    }

    private void endOcrPanel(boolean complete) {
        if (ocrProgress == null) return;
        String end = ocrProgress.end(complete);
        ocrTitle.setText(end);
        ocrBox.announceForAccessibility(end);
        ocrProgress = null;
    }

    /** Teaches our OCR the letter shapes by drawing them with the fonts of the phone. */
    private Ocr createOcr() {
        Ocr ocr = new Ocr();
        Bitmap bm = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bm);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(64);
        int[] dots = new int[128 * 128];
        boolean[] ink = new boolean[128 * 128];
        android.graphics.Typeface[] faces = {android.graphics.Typeface.SANS_SERIF,
                android.graphics.Typeface.SERIF, android.graphics.Typeface.MONOSPACE};
        for (android.graphics.Typeface face : faces) {
            for (int style = 0; style < 2; style++) {   // normal and bold
                paint.setTypeface(android.graphics.Typeface.create(face, style));
                android.graphics.Rect h = new android.graphics.Rect();
                paint.getTextBounds("H", 0, 1, h);
                for (int k = 0; k < Ocr.CHARS.length(); k++) {
                    bm.eraseColor(Color.WHITE);
                    canvas.drawText(Ocr.CHARS, k, k + 1, 30, 90, paint);
                    bm.getPixels(dots, 0, 128, 0, 0, 128, 128);
                    for (int i = 0; i < dots.length; i++) ink[i] = (dots[i] & 255) < 128;
                    ocr.teach(Ocr.CHARS.charAt(k), ink, 128, 128, 90, h.height());
                }
            }
        }
        bm.recycle();
        return ocr;
    }

    private ArabicOcr arabicOcr;

    /** Teaches our Arabic / Urdu OCR every letter form with the Naskh fonts of the phone. */
    private ArabicOcr createArabicOcr() {
        ArabicOcr ocr = new ArabicOcr();
        Bitmap bm = Bitmap.createBitmap(256, 192, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bm);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(64);
        paint.setTextLocale(new java.util.Locale("ar"));   // Naskh shapes, not Nastaliq
        int[] dots = new int[256 * 192];
        boolean[] ink = new boolean[256 * 192];
        android.graphics.Typeface[] faces = {android.graphics.Typeface.SERIF, android.graphics.Typeface.SANS_SERIF};
        for (android.graphics.Typeface face : faces) {
            for (int style = 0; style < 2; style++) {
                paint.setTypeface(android.graphics.Typeface.create(face, style));
                android.graphics.Rect alef = new android.graphics.Rect();
                paint.getTextBounds("\u0627", 0, 1, alef);
                for (ArabicOcr.Sample sample : ArabicOcr.samples()) {
                    bm.eraseColor(Color.WHITE);
                    canvas.drawText(sample.draw, 80, 120, paint);
                    bm.getPixels(dots, 0, 256, 0, 0, 256, 192);
                    for (int i = 0; i < dots.length; i++) ink[i] = (dots[i] & 255) < 128;
                    ocr.teach(sample, ink, 256, 192, 120, -alef.top);
                }
            }
        }
        bm.recycle();
        return ocr;
    }

    private NastaliqOcr nastaliqOcr;
    private boolean nastaliqTried;

    /** Draws every Urdu ligature with the Nastaliq font of the phone. Null if the phone has no such font. */
    private NastaliqOcr createNastaliqOcr() {
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(64);
        int w = 640, h = 384;
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bm);
        int[] dots = new int[w * h];
        boolean[] ink = new boolean[w * h];
        try {
            // if Urdu and Arabic text are drawn the same, the phone has no separate Nastaliq font
            paint.setTextLocale(new java.util.Locale("ar"));
            float naskhWidth = paint.measureText("\u0628\u062C\u0645\u062D");
            paint.setTextLocale(new java.util.Locale("ur"));
            if (Math.abs(paint.measureText("\u0628\u062C\u0645\u062D") - naskhWidth) < 0.5f) return null;
            android.graphics.Rect alef = new android.graphics.Rect();
            paint.getTextBounds("\u0627", 0, 1, alef);
            NastaliqOcr ocr = new NastaliqOcr();
            for (String ligature : ocr.samples()) {
                if (Thread.currentThread().isInterrupted()) break;
                bm.eraseColor(Color.WHITE);
                canvas.drawText(ligature, 120, 250, paint);
                bm.getPixels(dots, 0, w, 0, 0, w, h);
                for (int i = 0; i < dots.length; i++) ink[i] = (dots[i] & 255) < 128;
                ocr.teach(ligature, ink, w, h, alef.height());
            }
            return ocr;
        } finally {
            bm.recycle();
        }
    }

    private String readPicture(Ocr ocr, int page) {
        Bitmap bm = renderBitmap(page, 1800);
        if (bm == null) return "";
        try {
            int w = bm.getWidth(), h = bm.getHeight();
            if ((long) w * h > 6000000L) return "";   // unusually long page: not enough memory to read it safely
            int[] dots = new int[w * h];
            bm.getPixels(dots, 0, w, 0, 0, w, h);
            if (ArabicOcr.looksJoined(dots, w, h)) {   // Arabic or Urdu page
                if (arabicOcr == null) arabicOcr = createArabicOcr();
                if (!nastaliqTried) {
                    nastaliqTried = true;
                    nastaliqOcr = createNastaliqOcr();
                }
                StringBuilder text = new StringBuilder();
                for (PageImage.Block b : PageImage.blocks(dots, w, h)) {
                    if (Thread.currentThread().isInterrupted()) break;
                    String part = arabicOcr.read(b.ink, b.w, b.h);
                    if (nastaliqOcr != null) {
                        String nastaliq = nastaliqOcr.read(b.ink, b.w, b.h);
                        // keep the reading that makes more real words
                        if (nastaliqOcr.knownWords(nastaliq) > nastaliqOcr.knownWords(part)) part = nastaliq;
                    }
                    if (part.length() > 0) text.append(part).append('\n');
                }
                return text.toString().trim();
            }
            return ocr.read(dots, w, h);
        } catch (OutOfMemoryError e) {
            return "";
        } finally {
            bm.recycle();
        }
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

    private String textOfRow(int i) {
        if (extracted == null) return readPages.get(i);
        if (!hasText) return "No text could be read in this PDF. OCR reads clean printed English, and (experimental) Arabic and Urdu (Naskh, and Nastaliq where the phone has that font).";
        int end = i + 1 < pageOffsets.length ? pageOffsets[i + 1] : extracted.length();
        return extracted.substring(pageOffsets[i], end);
    }

    private class TextAdapter extends BaseAdapter {
        @Override public int getCount() { return extracted == null ? readPages.size() : (hasText ? pageOffsets.length : 1); }
        @Override public Object getItem(int i) { return null; }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            TextView t = (TextView) convert;
            if (t == null) {
                t = new TextView(PdfViewerActivity.this);
                t.setTextSize(18);
                t.setPadding(dp(16), dp(8), dp(16), dp(8));
                t.setTextIsSelectable(true);
            }
            android.text.SpannableString s = new android.text.SpannableString(textOfRow(pos));
            int at = hasText && hitStart >= 0 ? hitStart - pageOffsets[pos] : -1;
            if (at >= 0 && at < s.length()) {
                s.setSpan(new BackgroundColorSpan(0xFFFFEB3B), at, Math.min(s.length(), at + hitLength),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            t.setText(s, TextView.BufferType.SPANNABLE);
            return t;
        }
    }

    /** Shows the page of this place in the text, then moves down to its line. */
    private void scrollToOffset(final int offset) {
        if (pageOffsets.length == 0) return;
        final int page = pageAt(offset) - 1;
        textList.setSelection(page);
        textList.post(new Runnable() {
            @Override public void run() {
                View row = textList.getChildAt(page - textList.getFirstVisiblePosition());
                if (!(row instanceof TextView)) return;
                Layout lay = ((TextView) row).getLayout();
                if (lay == null) return;
                int line = lay.getLineForOffset(Math.max(0, offset - pageOffsets[page]));
                textList.setSelectionFromTop(page, -Math.max(0, lay.getLineTop(line) - dp(40)));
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

    /** The next match in the text of the PDF, skipping the "Page N" lines that this screen adds. */
    private int findOutsideHeadings(int from) {
        int i = indexOfIgnoreCase(extracted, lastQuery, from);
        while (i >= 0) {
            int start = pageOffsets[pageAt(i) - 1];
            if (i >= extracted.indexOf('\n', start)) break;
            i = indexOfIgnoreCase(extracted, lastQuery, i + 1);
        }
        return i;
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
        int i = findOutsideHeadings(searchFrom);
        boolean wrapped = false;
        if (i < 0 && searchFrom > 0) {
            i = findOutsideHeadings(0);
            wrapped = true;
        }
        if (i < 0) {
            say("\"" + lastQuery + "\" was not found");
            return;
        }
        searchFrom = i + Math.max(1, lastQuery.length());
        hitStart = i;
        hitLength = lastQuery.length();
        textAdapter.notifyDataSetChanged();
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
        if (mode == MODE_TEXT && extracted != null) return textList.getFirstVisiblePosition();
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
