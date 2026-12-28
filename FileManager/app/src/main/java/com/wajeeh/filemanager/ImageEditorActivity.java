package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Path;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.LinkedList;
import java.util.Locale;

/**
 * Photo editor. Opens when an image is tapped (Images button, folders ...).
 * Tools: Crop, Rotate, Flip, Blur, Pixelate, Erase, Eraser to transparent, Draw, Text,
 * Brightness / Contrast / Saturation, Filters, Sharpen, Resize, Undo / Redo, Save, Share.
 * Every finger tool also has a "by numbers" way so it can be used with a screen reader.
 */
public class ImageEditorActivity extends Activity {

    private static final int UNDO_MAX = 5;

    private File file;
    private Bitmap bmp;
    private EditorView view;
    private TextView status;
    private LinearLayout barMain;
    private LinearLayout barCrop;

    private final LinkedList<Bitmap> undo = new LinkedList<Bitmap>();
    private final LinkedList<Bitmap> redo = new LinkedList<Bitmap>();

    private boolean changed = false;
    private boolean transparent = false;
    private boolean reduced = false;
    private int origW = 0, origH = 0;

    private int mode = EditorView.MODE_NONE;
    private int brushPct = 10;
    private int blurPct = 40;
    private int pixPct = 20;
    private int colorIdx = 0;

    private static final String[] COLOR_NAMES = {
            "Red", "Green", "Blue", "Yellow", "Black", "White", "Orange", "Purple"};
    private static final int[] COLORS = {
            0xFFE53935, 0xFF43A047, 0xFF1E88E5, 0xFFFDD835, 0xFF000000, 0xFFFFFFFF, 0xFFFB8C00, 0xFF8E24AA};

    private interface IntCb { void on(int v); }

    private interface FourCb { void on(int[] v); }

    // ------------------------------------------------------------------
    // Screen
    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String p = getIntent().getStringExtra("path");
        if (p == null) {
            finish();
            return;
        }
        file = new File(p);
        setTitle(file.getName());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        Button moreBtn = makeBtn("More", new View.OnClickListener() {
            @Override public void onClick(View v) { showTools(); }
        });
        moreBtn.setContentDescription("More options: undo, redo, save, crop, rotate, blur, erase and other edit tools");
        root.addView(moreBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(14);
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Opening image...");
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        view = new EditorView(this);
        view.setContentDescription("Photo " + file.getName());
        view.setListener(new EditorView.Listener() {
            @Override public void onStroke(Path path) {
                applyPathTool(mode, path, false);
            }
            @Override public void onCropChanged(RectF r) {
                cropStatus();
            }
        });
        root.addView(view, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        barMain = new LinearLayout(this);
        barMain.setOrientation(LinearLayout.HORIZONTAL);
        barMain.addView(makeBtn("Undo", new View.OnClickListener() {
            @Override public void onClick(View v) { doUndo(); }
        }), btnLp());
        barMain.addView(makeBtn("Redo", new View.OnClickListener() {
            @Override public void onClick(View v) { doRedo(); }
        }), btnLp());
        barMain.addView(makeBtn("Tools", new View.OnClickListener() {
            @Override public void onClick(View v) { showTools(); }
        }), btnLp());
        barMain.addView(makeBtn("Save", new View.OnClickListener() {
            @Override public void onClick(View v) { showSave(); }
        }), btnLp());
        // barMain (Undo/Redo/Tools/Save) is not shown any more: everything is inside the top "More" button

        barCrop = new LinearLayout(this);
        barCrop.setOrientation(LinearLayout.HORIZONTAL);
        barCrop.addView(makeBtn("Apply crop", new View.OnClickListener() {
            @Override public void onClick(View v) { applyCrop(); }
        }), btnLp());
        barCrop.addView(makeBtn("Cancel crop", new View.OnClickListener() {
            @Override public void onClick(View v) { cancelCrop(); }
        }), btnLp());
        barCrop.setVisibility(View.GONE);
        root.addView(barCrop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        loadImage();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private Button makeBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(Tap.w(l));
        return b;
    }

    private LinearLayout.LayoutParams btnLp() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private void toast(String m) {
        DetailLog.toast(DetailLog.IMAGE_EDIT, this, m, Toast.LENGTH_LONG).show();
    }

    private void say(String msg) {
        DetailLog.add(DetailLog.IMAGE_EDIT, msg);
        if (bmp == null) {
            status.setText(msg);
        } else {
            status.setText(msg + " (" + bmp.getWidth() + " x " + bmp.getHeight() + " pixels)");
        }
    }

    // ------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------

    private static Bitmap decode(File f, int[] dims, boolean[] reducedOut) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int sample = 1;   // always full size: the photo is never made smaller
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
            o2.inMutable = true;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
            if (b == null) return null;
            reducedOut[0] = sample > 1;

            int ori = ExifInterface.ORIENTATION_NORMAL;
            try {
                ExifInterface ex = new ExifInterface(f.getAbsolutePath());
                ori = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } catch (Throwable ignored) {
            }
            Matrix m = new Matrix();
            boolean swap = false;
            switch (ori) {
                case 2: m.postScale(-1, 1); break;                          // flip horizontal
                case 3: m.postRotate(180); break;
                case 4: m.postScale(1, -1); break;                          // flip vertical
                case 5: m.postRotate(90); m.postScale(-1, 1); swap = true; break;
                case 6: m.postRotate(90); swap = true; break;
                case 7: m.postRotate(270); m.postScale(-1, 1); swap = true; break;
                case 8: m.postRotate(270); swap = true; break;
                default: break;
            }
            if (!m.isIdentity()) {
                b = ImageOps.transform(b, m);
            } else {
                b = ImageOps.ensureMutable(b, null);
            }
            dims[0] = swap ? o.outHeight : o.outWidth;
            dims[1] = swap ? o.outWidth : o.outHeight;
            return b;
        } catch (Throwable t) {
            Logger.log("Image decode failed " + f.getAbsolutePath(), t);
            return null;
        }
    }

    private void loadImage() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Open: " + file.getName());
        final Bitmap[] out = new Bitmap[1];
        final int[] dims = new int[2];
        final boolean[] red = new boolean[1];
        Work.run(this, "Opening image, please wait...", new Work.Job() {
            @Override public String run() {
                out[0] = decode(file, dims, red);
                return null;
            }
        }, new Runnable() {
            @Override public void run() {
                if (out[0] == null) {
                    toast("This image cannot be opened in the editor. Opening it with another app.");
                    Util.openExternal(ImageEditorActivity.this, file);
                    finish();
                    return;
                }
                bmp = out[0];
                origW = dims[0];
                origH = dims[1];
                reduced = red[0];
                view.setBitmap(bmp);
                refreshBrush();
                say("Photo opened. Press More at the top to edit");
                Logger.log("Image editor opened " + file.getAbsolutePath());
            }
        });
    }

    // ------------------------------------------------------------------
    // Undo / redo
    // ------------------------------------------------------------------

    /** How many undo steps fit in memory (big photos get fewer steps, but the photo itself is never reduced). */
    private int undoLimit() {
        if (bmp == null) return 1;
        long per = Math.max(1L, (long) bmp.getWidth() * bmp.getHeight() * 4L);
        long budget = Runtime.getRuntime().maxMemory() / 2L;
        long n = budget / per - 1L;
        return (int) Math.max(1L, Math.min((long) UNDO_MAX, n));
    }

    private void commit(Bitmap nb) {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Change applied, size " + nb.getWidth() + " x " + nb.getHeight());
        if (nb == bmp) nb = bmp.copy(Bitmap.Config.ARGB_8888, true);
        undo.addLast(bmp);
        while (undo.size() > undoLimit()) {
            Bitmap old = undo.removeFirst();
            old.recycle();
        }
        for (Bitmap r : redo) r.recycle();
        redo.clear();
        bmp = nb;
        changed = true;
        view.setBitmap(bmp);
        refreshBrush();
    }

    private void doUndo() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Undo");
        if (bmp == null) return;
        if (mode == EditorView.MODE_CROP) cancelCrop();
        if (undo.isEmpty()) {
            say("Nothing to undo");
            return;
        }
        redo.addLast(bmp);
        while (redo.size() > undoLimit()) {
            Bitmap old = redo.removeFirst();
            old.recycle();
        }
        bmp = undo.removeLast();
        changed = true;
        view.setBitmap(bmp);
        refreshBrush();
        say("Undone");
    }

    private void doRedo() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Redo");
        if (bmp == null) return;
        if (mode == EditorView.MODE_CROP) cancelCrop();
        if (redo.isEmpty()) {
            say("Nothing to redo");
            return;
        }
        undo.addLast(bmp);
        bmp = redo.removeLast();
        changed = true;
        view.setBitmap(bmp);
        refreshBrush();
        say("Redone");
    }

    // ------------------------------------------------------------------
    // Tools menu
    // ------------------------------------------------------------------

    private void showTools() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Tools opened");
        if (bmp == null) return;
        final String[] tools = {
                "Crop",                                              // 0
                "Rotate left 90 degrees",                            // 1
                "Rotate right 90 degrees",                           // 2
                "Rotate 180 degrees",                                // 3
                "Flip horizontal (mirror)",                          // 4
                "Flip vertical",                                     // 5
                "Blur whole photo",                                  // 6
                "Blur with finger (brush)",                          // 7
                "Blur an area by numbers",                           // 8
                "Pixelate with finger (brush)",                      // 9
                "Pixelate an area by numbers",                       // 10
                "Erase with finger (fills from surroundings)",       // 11
                "Erase an area by numbers (fills from surroundings)",// 12
                "Eraser to transparent (finger)",                    // 13
                "Draw with finger (pen)",                            // 14
                "Add text",                                          // 15
                "Brightness, contrast, saturation",                  // 16
                "Filters and sharpen",                               // 17
                "Resize",                                            // 18
                "Brush size and strength settings",                  // 19
                "Pen and text color",                                // 20
                "Stop finger tool (view only)"                       // 21
                ,"Straighten (turn by a small angle)"                // 22
                ,"Eraser to transparent, an area by numbers"         // 23
        };
        final String[] items = new String[tools.length + 3];
        items[0] = "Undo";
        items[1] = "Redo";
        items[2] = "Save or share";
        System.arraycopy(tools, 0, items, 3, tools.length);
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) { doUndo(); return; }
                        if (which == 1) { doRedo(); return; }
                        if (which == 2) { showSave(); return; }
                        which -= 3;
                        switch (which) {
                            case 0: showCropMenu(); break;
                            case 1: rotate(-90); break;
                            case 2: rotate(90); break;
                            case 3: rotate(180); break;
                            case 4: flip(true); break;
                            case 5: flip(false); break;
                            case 6: blurWhole(); break;
                            case 7: startBrush(ImageOps.TOOL_BLUR,
                                    "Blur brush on. Drag your finger over the part to blur"); break;
                            case 8: areaByNumbers(ImageOps.TOOL_BLUR, "Blur an area"); break;
                            case 9: startBrush(ImageOps.TOOL_PIX,
                                    "Pixelate brush on. Drag your finger over the part to hide"); break;
                            case 10: areaByNumbers(ImageOps.TOOL_PIX, "Pixelate an area"); break;
                            case 11: startBrush(ImageOps.TOOL_ERASE,
                                    "Erase brush on. Drag your finger over what you want to remove"); break;
                            case 12: areaByNumbers(ImageOps.TOOL_ERASE, "Erase an area"); break;
                            case 13: startBrush(ImageOps.TOOL_TRANS,
                                    "Eraser to transparent on. Drag your finger over the part to erase"); break;
                            case 14: startBrush(ImageOps.TOOL_DRAW,
                                    "Pen on, color " + COLOR_NAMES[colorIdx] + ". Draw with your finger"); break;
                            case 15: addText(); break;
                            case 16: showAdjust(); break;
                            case 17: showFilters(); break;
                            case 18: showResize(); break;
                            case 19: showSettings(); break;
                            case 20: showColors(); break;
                            case 22: askStraighten(); break;
                            case 23: areaByNumbers(ImageOps.TOOL_TRANS, "Erase to transparent"); break;
                            default:
                                stopBrush();
                                say("Finger tool stopped");
                                break;
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Brush helpers
    // ------------------------------------------------------------------

    private float brushPx() {
        if (bmp == null) return 20f;
        return Math.max(3f, Math.max(bmp.getWidth(), bmp.getHeight()) * brushPct / 300f);
    }

    private int blurRadius() {
        if (bmp == null) return 10;
        return Math.max(2, (int) (Math.max(bmp.getWidth(), bmp.getHeight()) * blurPct / 1500f));
    }

    private int pixBlock() {
        if (bmp == null) return 10;
        return Math.max(4, (int) (Math.max(bmp.getWidth(), bmp.getHeight()) * pixPct / 800f));
    }

    private int overlayColor() {
        switch (mode) {
            case ImageOps.TOOL_BLUR: return 0x883355FF;
            case ImageOps.TOOL_PIX: return 0x88AA33FF;
            case ImageOps.TOOL_ERASE: return 0x88FF3333;
            case ImageOps.TOOL_TRANS: return 0x88FF8800;
            case ImageOps.TOOL_DRAW: return COLORS[colorIdx];
            default: return 0x883355FF;
        }
    }

    private void refreshBrush() {
        view.setBrush(brushPx(), overlayColor());
    }

    private void startBrush(int tool, String help) {
        if (bmp == null) return;
        if (mode == EditorView.MODE_CROP) cancelCrop();
        mode = tool;
        view.setMode(tool);
        refreshBrush();
        say(help);
    }

    private void stopBrush() {
        mode = EditorView.MODE_NONE;
        view.setMode(EditorView.MODE_NONE);
    }

    // ------------------------------------------------------------------
    // Apply path based tools (finger strokes and numeric areas)
    // ------------------------------------------------------------------

    private void applyPathTool(final int tool, final Path path, final boolean fill) {
        if (bmp == null || tool < 10) return;
        final Bitmap src = bmp;
        final float bw = brushPx();
        final int param = tool == ImageOps.TOOL_BLUR ? blurRadius() : pixBlock();
        final int color = COLORS[colorIdx];
        final Bitmap[] out = new Bitmap[1];
        Work.run(this, "Please wait...", new Work.Job() {
            @Override public String run() {
                try {
                    out[0] = ImageOps.renderTool(src, tool, path, fill, bw, param, color);
                } catch (OutOfMemoryError e) {
                    Logger.log("Out of memory in tool " + tool, e);
                }
                return null;
            }
        }, new Runnable() {
            @Override public void run() {
                if (out[0] == null) {
                    toast("Could not apply (not enough memory)");
                    return;
                }
                if (tool == ImageOps.TOOL_TRANS) transparent = true;
                commit(out[0]);
                say(toolDone(tool));
            }
        });
    }

    private String toolDone(int tool) {
        switch (tool) {
            case ImageOps.TOOL_BLUR: return "Blurred";
            case ImageOps.TOOL_PIX: return "Pixelated";
            case ImageOps.TOOL_ERASE: return "Erased";
            case ImageOps.TOOL_TRANS: return "Erased to transparent";
            default: return "Done";
        }
    }

    private void areaByNumbers(final int tool, String title) {
        if (bmp == null) return;
        askFour(title + " (percent of the photo)",
                new String[]{"Left edge (%)", "Top edge (%)", "Right edge (%)", "Bottom edge (%)"},
                new int[]{25, 25, 75, 75},
                new FourCb() {
                    @Override public void on(int[] v) {
                        int l = v[0], t = v[1], r = v[2], b = v[3];
                        if (l < 0 || t < 0 || r > 100 || b > 100 || l >= r || t >= b) {
                            toast("Please enter valid numbers: left smaller than right, top smaller than bottom, all 0 to 100");
                            return;
                        }
                        float W = bmp.getWidth(), H = bmp.getHeight();
                        Path p = new Path();
                        p.addRect(W * l / 100f, H * t / 100f, W * r / 100f, H * b / 100f, Path.Direction.CW);
                        applyPathTool(tool, p, true);
                    }
                });
    }

    private void blurWhole() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Blur whole picture");
        if (bmp == null) return;
        final LinearLayout box = vbox();
        addSeek(box, "Blur strength", 100, blurPct, 0, new IntCb() {
            @Override public void on(int v) { blurPct = Math.max(1, v); }
        });
        new AlertDialog.Builder(this)
                .setTitle("Blur whole photo")
                .setView(scroll(box))
                .setPositiveButton("Apply", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        final Bitmap src = bmp;
                        final int r = blurRadius();
                        final Bitmap[] out = new Bitmap[1];
                        Work.run(ImageEditorActivity.this, "Blurring, please wait...", new Work.Job() {
                            @Override public String run() {
                                try {
                                    out[0] = ImageOps.boxBlur(src, r);
                                } catch (OutOfMemoryError e) {
                                    Logger.log("Out of memory in blur", e);
                                }
                                return null;
                            }
                        }, new Runnable() {
                            @Override public void run() {
                                if (out[0] == null) {
                                    toast("Could not blur (not enough memory)");
                                    return;
                                }
                                commit(out[0]);
                                say("Whole photo blurred");
                            }
                        });
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Rotate / flip
    // ------------------------------------------------------------------

    private void rotate(float deg) {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Rotate " + deg + " degrees");
        if (bmp == null) return;
        if (mode == EditorView.MODE_CROP) cancelCrop();
        try {
            Matrix m = new Matrix();
            m.postRotate(deg);
            commit(ImageOps.transform(bmp, m));
            say("Rotated " + (int) deg + " degrees");
        } catch (OutOfMemoryError e) {
            Logger.log("Out of memory in rotate", e);
            toast("Not enough memory");
        }
    }

    private void flip(boolean horizontal) {
        DetailLog.add(DetailLog.IMAGE_EDIT, horizontal ? "Flip horizontal" : "Flip vertical");
        if (bmp == null) return;
        if (mode == EditorView.MODE_CROP) cancelCrop();
        try {
            Matrix m = new Matrix();
            if (horizontal) m.postScale(-1, 1); else m.postScale(1, -1);
            commit(ImageOps.transform(bmp, m));
            say(horizontal ? "Flipped horizontally" : "Flipped vertically");
        } catch (OutOfMemoryError e) {
            Logger.log("Out of memory in flip", e);
            toast("Not enough memory");
        }
    }

    // ------------------------------------------------------------------
    // Crop
    // ------------------------------------------------------------------

    private void showCropMenu() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Crop menu");
        if (bmp == null) return;
        final String[] items = {
                "Crop by dragging the frame",
                "Square 1:1",
                "Photo 4:3",
                "Portrait 3:4",
                "Wide 16:9",
                "Tall 9:16",
                "Photo 3:2",
                "Crop by numbers (cut from each side, in percent)"
        };
        new AlertDialog.Builder(this)
                .setTitle("Crop")
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        float W = bmp.getWidth(), H = bmp.getHeight();
                        switch (which) {
                            case 0:
                                startCrop(new RectF(W * 0.1f, H * 0.1f, W * 0.9f, H * 0.9f));
                                break;
                            case 1: startCrop(ratioRect(1, 1)); break;
                            case 2: startCrop(ratioRect(4, 3)); break;
                            case 3: startCrop(ratioRect(3, 4)); break;
                            case 4: startCrop(ratioRect(16, 9)); break;
                            case 5: startCrop(ratioRect(9, 16)); break;
                            case 6: startCrop(ratioRect(3, 2)); break;
                            default: cropByNumbers(); break;
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private RectF ratioRect(float rw, float rh) {
        float W = bmp.getWidth(), H = bmp.getHeight();
        float w = W, h = W * rh / rw;
        if (h > H) {
            h = H;
            w = H * rw / rh;
        }
        float l = (W - w) / 2f, t = (H - h) / 2f;
        return new RectF(l, t, l + w, t + h);
    }

    private void cropByNumbers() {
        askFour("Cut away from each side (percent)",
                new String[]{"From left (%)", "From top (%)", "From right (%)", "From bottom (%)"},
                new int[]{10, 10, 10, 10},
                new FourCb() {
                    @Override public void on(int[] v) {
                        int l = v[0], t = v[1], r = v[2], b = v[3];
                        if (l < 0 || t < 0 || r < 0 || b < 0 || l + r >= 95 || t + b >= 95) {
                            toast("Please enter valid numbers. Left plus right and top plus bottom must each stay under 95");
                            return;
                        }
                        float W = bmp.getWidth(), H = bmp.getHeight();
                        startCrop(new RectF(W * l / 100f, H * t / 100f, W * (1f - r / 100f), H * (1f - b / 100f)));
                    }
                });
    }

    private void startCrop(RectF r) {
        mode = EditorView.MODE_CROP;
        view.setMode(EditorView.MODE_CROP);
        view.setCropRect(r);
        barMain.setVisibility(View.GONE);
        barCrop.setVisibility(View.VISIBLE);
        cropStatus();
    }

    private void cropStatus() {
        if (bmp == null || mode != EditorView.MODE_CROP) return;
        RectF r = view.getCrop();
        float W = bmp.getWidth(), H = bmp.getHeight();
        status.setText(String.format(Locale.US,
                "Crop frame: left %d%%, top %d%%, right %d%%, bottom %d%%, size %d x %d pixels. "
                        + "Drag the edges or corners to change, then press Apply crop.",
                Math.round(r.left * 100f / W), Math.round(r.top * 100f / H),
                Math.round(r.right * 100f / W), Math.round(r.bottom * 100f / H),
                Math.round(r.width()), Math.round(r.height())));
    }

    private void exitCropMode() {
        mode = EditorView.MODE_NONE;
        view.setMode(EditorView.MODE_NONE);
        barCrop.setVisibility(View.GONE);
        barMain.setVisibility(View.VISIBLE);
    }

    private void cancelCrop() {
        if (mode != EditorView.MODE_CROP) return;
        exitCropMode();
        say("Crop cancelled");
    }

    private void applyCrop() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Apply crop");
        if (bmp == null || mode != EditorView.MODE_CROP) return;
        RectF r = view.getCrop();
        int l = Math.max(0, Math.round(r.left));
        int t = Math.max(0, Math.round(r.top));
        int w = Math.min(bmp.getWidth() - l, Math.round(r.width()));
        int h = Math.min(bmp.getHeight() - t, Math.round(r.height()));
        if (w < 4 || h < 4) {
            toast("Crop frame is too small");
            return;
        }
        try {
            Bitmap c = Bitmap.createBitmap(bmp, l, t, w, h);
            c = ImageOps.ensureMutable(c, bmp);
            exitCropMode();
            commit(c);
            say("Cropped");
        } catch (OutOfMemoryError e) {
            Logger.log("Out of memory in crop", e);
            toast("Not enough memory");
        }
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    private void addText() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Add text");
        if (bmp == null) return;
        final EditText et = new EditText(this);
        et.setHint("Type the text");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(2);
        LinearLayout box = vbox();
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("Add text (color: " + COLOR_NAMES[colorIdx] + ")")
                .setView(scroll(box))
                .setPositiveButton("Next", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        final String text = et.getText().toString();
                        if (text.trim().length() == 0) {
                            toast("No text entered");
                            return;
                        }
                        chooseTextPosition(text);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void chooseTextPosition(final String text) {
        new AlertDialog.Builder(this)
                .setTitle("Where to put the text")
                .setItems(new String[]{"Top", "Center", "Bottom"}, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        try {
                            float size = brushPx() * 2f;
                            commit(ImageOps.drawText(bmp, text, size, COLORS[colorIdx], which));
                            say("Text added");
                        } catch (OutOfMemoryError e) {
                            Logger.log("Out of memory in text", e);
                            toast("Not enough memory");
                        }
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Brightness / contrast / saturation, filters, resize, settings, colors
    // ------------------------------------------------------------------

    private void showAdjust() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Adjust light and colour");
        if (bmp == null) return;
        final int[] val = {100, 100, 100};
        final LinearLayout box = vbox();
        addSeek(box, "Brightness", 200, 100, 100, new IntCb() {
            @Override public void on(int v) { val[0] = v; previewAdjust(val); }
        });
        addSeek(box, "Contrast", 200, 100, 100, new IntCb() {
            @Override public void on(int v) { val[1] = v; previewAdjust(val); }
        });
        addSeek(box, "Saturation", 200, 100, 100, new IntCb() {
            @Override public void on(int v) { val[2] = v; previewAdjust(val); }
        });
        new AlertDialog.Builder(this)
                .setTitle("Brightness, contrast, saturation")
                .setView(scroll(box))
                .setPositiveButton("Apply", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            ColorMatrix cm = ImageOps.adjustMatrix(val[0] - 100, val[1] - 100, val[2] - 100);
                            commit(ImageOps.applyMatrix(bmp, cm));
                            say("Adjusted");
                        } catch (OutOfMemoryError e) {
                            Logger.log("Out of memory in adjust", e);
                            toast("Not enough memory");
                        }
                    }
                }))
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        view.setPreview(null);
                    }
                })
                .show();
    }

    private void previewAdjust(int[] val) {
        ColorMatrix cm = ImageOps.adjustMatrix(val[0] - 100, val[1] - 100, val[2] - 100);
        view.setPreview(new ColorMatrixColorFilter(cm));
    }

    private void showFilters() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Filters");
        if (bmp == null) return;
        new AlertDialog.Builder(this)
                .setTitle("Filters")
                .setItems(ImageOps.FILTER_NAMES, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, final int which) {
                        final Bitmap src = bmp;
                        final Bitmap[] out = new Bitmap[1];
                        Work.run(ImageEditorActivity.this, "Please wait...", new Work.Job() {
                            @Override public String run() {
                                try {
                                    if (which == 7) {
                                        out[0] = ImageOps.sharpen(src);
                                    } else {
                                        out[0] = ImageOps.applyMatrix(src, ImageOps.filterMatrix(which));
                                    }
                                } catch (OutOfMemoryError e) {
                                    Logger.log("Out of memory in filter", e);
                                }
                                return null;
                            }
                        }, new Runnable() {
                            @Override public void run() {
                                if (out[0] == null) {
                                    toast("Could not apply (not enough memory)");
                                    return;
                                }
                                commit(out[0]);
                                say(ImageOps.FILTER_NAMES[which] + " applied");
                            }
                        });
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void askStraighten() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Straighten");
        FileOps.prompt(this, "Angle from -45 to 45 (minus turns left)", "For example 2.5", "", false,
                new FileOps.Input() {
                    @Override public void ok(String s) {
                        try {
                            float deg = Float.parseFloat(s.trim());
                            if (!(Math.abs(deg) <= 45) || bmp == null) throw new NumberFormatException();
                            if (mode == EditorView.MODE_CROP) cancelCrop();
                            commit(ImageOps.ensureMutable(PhotoExtras.straighten(bmp, deg), bmp));
                            say("Straightened. Undo is in More");
                        } catch (NumberFormatException e) {
                            say("Type a number from -45 to 45");
                        } catch (OutOfMemoryError e) {
                            say("Not enough memory for this photo");
                        }
                    }
                }, null);
    }

    private void showResize() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Resize");
        if (bmp == null) return;
        final String[] items = {
                "Smaller: 75 percent", "Smaller: 50 percent", "Smaller: 25 percent",
                "Larger: 150 percent", "Larger: 200 percent", "Custom width in pixels"};
        new AlertDialog.Builder(this)
                .setTitle("Resize (now " + bmp.getWidth() + " x " + bmp.getHeight() + ")")
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: resizeTo(0.75f); break;
                            case 1: resizeTo(0.5f); break;
                            case 2: resizeTo(0.25f); break;
                            case 3: resizeTo(1.5f); break;
                            case 4: resizeTo(2f); break;
                            default: resizeCustom(); break;
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void resizeTo(float f) {
        resizeToWidth(Math.round(bmp.getWidth() * f));
    }

    private void resizeCustom() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setHint("New width in pixels (height follows)");
        LinearLayout box = vbox();
        box.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("Custom width")
                .setView(scroll(box))
                .setPositiveButton("Resize", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        int nw = parse(et.getText().toString());
                        if (nw < 16) {
                            toast("Please enter a width of at least 16");
                            return;
                        }
                        resizeToWidth(nw);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void resizeToWidth(int nw) {
        if (bmp == null) return;
        int nh = Math.round(nw * (float) bmp.getHeight() / bmp.getWidth());
        if (nw < 16 || nh < 16) {
            toast("That is too small");
            return;
        }
        if (nw > 4096 || nh > 4096) {
            toast("That is too large for the editor (limit 4096 pixels)");
            return;
        }
        try {
            Bitmap r = Bitmap.createScaledBitmap(bmp, nw, nh, true);
            r = ImageOps.ensureMutable(r, bmp);
            commit(r);
            say("Resized");
        } catch (OutOfMemoryError e) {
            Logger.log("Out of memory in resize", e);
            toast("Not enough memory");
        }
    }

    private void showSettings() {
        final LinearLayout box = vbox();
        addSeek(box, "Brush size", 100, brushPct, 0, new IntCb() {
            @Override public void on(int v) { brushPct = Math.max(1, v); refreshBrush(); }
        });
        addSeek(box, "Blur strength", 100, blurPct, 0, new IntCb() {
            @Override public void on(int v) { blurPct = Math.max(1, v); }
        });
        addSeek(box, "Pixelate block size", 100, pixPct, 0, new IntCb() {
            @Override public void on(int v) { pixPct = Math.max(1, v); }
        });
        new AlertDialog.Builder(this)
                .setTitle("Brush size and strength")
                .setView(scroll(box))
                .setPositiveButton("Done", null)
                .show();
    }

    private void showColors() {
        new AlertDialog.Builder(this)
                .setTitle("Pen and text color")
                .setItems(COLOR_NAMES, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        colorIdx = which;
                        refreshBrush();
                        say("Color: " + COLOR_NAMES[which]);
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Small dialog helpers
    // ------------------------------------------------------------------

    private LinearLayout vbox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        return box;
    }

    private ScrollView scroll(View inner) {
        ScrollView sv = new ScrollView(this);
        sv.addView(inner);
        return sv;
    }

    /** shift: number subtracted from the bar value for display (so 0..200 can show -100..+100). */
    private void addSeek(LinearLayout box, final String label, int max, int progress, final int shift,
                         final IntCb cb) {
        final TextView tv = new TextView(this);
        tv.setText(label + ": " + (progress - shift));
        tv.setTextSize(16);
        tv.setPadding(0, dp(12), 0, 0);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgress(progress);
        sb.setContentDescription(label + ", " + (progress - shift));
        sb.setOnSeekBarChangeListener(Tap.w(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                tv.setText(label + ": " + (p - shift));
                s.setContentDescription(label + ", " + (p - shift));   // the real value, also below zero
                cb.on(p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        }));
        box.addView(tv);
        box.addView(sb);
    }

    private int parse(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return -1;
        }
    }

    private void askFour(String title, String[] labels, int[] defaults, final FourCb cb) {
        LinearLayout box = vbox();
        final EditText[] ets = new EditText[4];
        for (int i = 0; i < 4; i++) {
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextSize(16);
            box.addView(tv);
            ets[i] = new EditText(this);
            ets[i].setInputType(InputType.TYPE_CLASS_NUMBER);
            ets[i].setText(String.valueOf(defaults[i]));
            ets[i].setId(View.generateViewId());
            tv.setLabelFor(ets[i].getId());
            box.addView(ets[i]);
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(scroll(box))
                .setPositiveButton("OK", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        int[] v = new int[4];
                        for (int i = 0; i < 4; i++) v[i] = parse(ets[i].getText().toString());
                        cb.on(v);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------
    // Save / share
    // ------------------------------------------------------------------

    private static class Fmt {
        Bitmap.CompressFormat format;
        String ext;
    }

    private Fmt chooseFormat() {
        String e = Util.ext(file.getName());
        Fmt f = new Fmt();
        if (e.equals("png") || transparent) {
            f.format = Bitmap.CompressFormat.PNG;
            f.ext = "png";
        } else if (e.equals("webp")) {
            f.format = Bitmap.CompressFormat.WEBP;
            f.ext = "webp";
        } else if (e.equals("jpg") || e.equals("jpeg") || e.equals("jpe") || e.equals("jfif")) {
            f.format = Bitmap.CompressFormat.JPEG;
            f.ext = e;
        } else {
            f.format = Bitmap.CompressFormat.JPEG;
            f.ext = "jpg";
        }
        return f;
    }

    private static final String[] EXIF_TAGS = {
            "DateTime", "DateTimeOriginal", "DateTimeDigitized", "SubSecTime", "SubSecTimeOriginal",
            "SubSecTimeDigitized", "Make", "Model", "ExposureTime", "FNumber", "ISOSpeedRatings", "FocalLength",
            "Flash", "WhiteBalance", "GPSLatitude", "GPSLatitudeRef", "GPSLongitude", "GPSLongitudeRef",
            "GPSAltitude", "GPSAltitudeRef", "GPSTimeStamp", "GPSDateStamp"};

    /** A saved JPEG would lose the date taken, the camera and the place. They are copied from the original. */
    private static void copyExif(File from, File to) {
        try {
            ExifInterface src = new ExifInterface(from.getAbsolutePath());
            ExifInterface dst = new ExifInterface(to.getAbsolutePath());
            for (String tag : EXIF_TAGS) {
                String v = src.getAttribute(tag);
                if (v != null) dst.setAttribute(tag, v);
            }
            dst.setAttribute("Orientation", "1");   // the picture itself is already turned the right way up
            dst.saveAttributes();
        } catch (Throwable t) {
            Logger.log("EXIF copy failed", t);
        }
    }

    private static void writeBitmap(Bitmap b, File out, Bitmap.CompressFormat fmt) throws IOException {
        FileOutputStream os = new FileOutputStream(out);
        try {
            if (!b.compress(fmt, 95, os)) throw new IOException("Could not write the image");
            os.flush();
        } finally {
            os.close();
        }
    }

    private void showSave() {
        if (bmp == null) return;
        if (mode == EditorView.MODE_CROP) cancelCrop();
        new AlertDialog.Builder(this)
                .setTitle("Save")
                .setItems(new String[]{
                        "Save (replace the original photo)",
                        "Save as a new copy",
                        "Share"}, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) confirmOverwrite();
                        else if (which == 1) saveImage(false);
                        else shareImage();
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void confirmOverwrite() {
        String msg = "Replace \"" + file.getName() + "\" with the edited photo? This cannot be undone.";
        if (reduced) {
            msg += " This photo was very large (" + origW + " x " + origH
                    + ") and was reduced while editing, so the saved photo will be smaller. "
                    + "Use \"Save as a new copy\" to keep the original.";
        }
        new AlertDialog.Builder(this)
                .setTitle("Replace original")
                .setMessage(msg)
                .setPositiveButton("Yes, replace", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { saveImage(true); }
                }))
                .setNegativeButton("No", null)
                .show();
    }

    private void saveImage(final boolean overwrite) {
        DetailLog.add(DetailLog.IMAGE_EDIT, overwrite ? "Save over original" : "Save as new file");
        if (bmp == null) return;
        final Bitmap toSave = bmp;
        final Fmt fmt = chooseFormat();
        final File[] saved = new File[1];
        final boolean[] wasOverwrite = new boolean[1];
        Work.run(this, "Saving, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                File dir = file.getParentFile();
                String origExt = Util.ext(file.getName());
                boolean canOverwrite = overwrite && fmt.ext.equals(origExt);
                if (canOverwrite) {
                    long lm = file.lastModified();
                    String marks = PhotoMarks.id(file);
                    File tmp = new File(dir, "." + file.getName() + ".fmtmp");
                    writeBitmap(toSave, tmp, fmt.format);
                    if (fmt.format == Bitmap.CompressFormat.JPEG) copyExif(file, tmp);
                    if (!Util.move(tmp, file)) {
                        tmp.delete();
                        throw new IOException("Could not replace the original file");
                    }
                    file.setLastModified(lm);
                    PhotoMarks.replaced(ImageEditorActivity.this, marks, file);
                    saved[0] = file;
                    wasOverwrite[0] = true;
                } else {
                    String name = file.getName();
                    int i = name.lastIndexOf('.');
                    String base = i > 0 ? name.substring(0, i) : name;
                    File out = Util.uniqueFile(dir, base + "_edited." + fmt.ext);
                    writeBitmap(toSave, out, fmt.format);
                    if (fmt.format == Bitmap.CompressFormat.JPEG) copyExif(file, out);
                    saved[0] = out;
                }
                Logger.log("Image saved: " + saved[0].getAbsolutePath());
                return null;
            }
        }, new Runnable() {
            @Override public void run() {
                if (saved[0] == null || !saved[0].exists()) {
                    toast("Saving failed. See the log file in the Documents folder.");
                    return;
                }
                file = saved[0];
                setTitle(file.getName());
                changed = false;
                Util.changeStamp++;
                try {
                    MediaScannerConnection.scanFile(ImageEditorActivity.this,
                            new String[]{file.getAbsolutePath()}, null, null);
                } catch (Throwable ignored) {
                }
                say((wasOverwrite[0] ? "Saved over the original: " : "Saved as new file: ") + file.getName());
                toast((wasOverwrite[0] ? "Saved: " : "Saved as new file: ") + file.getName());
            }
        });
    }

    private void shareImage() {
        DetailLog.add(DetailLog.IMAGE_EDIT, "Share edited picture");
        if (bmp == null) return;
        final Bitmap toSave = bmp;
        final Fmt fmt = chooseFormat();
        final File[] out = new File[1];
        Work.run(this, "Preparing, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                File[] old = getCacheDir().listFiles();
                if (old != null) {
                    for (File o : old) {
                        if (o.getName().startsWith("share_") && o.lastModified() < System.currentTimeMillis() - 3600000L) {
                            o.delete();   // earlier copies prepared for sharing
                        }
                    }
                }
                File f = new File(getCacheDir(), "share_" + System.currentTimeMillis() + "." + fmt.ext);
                writeBitmap(toSave, f, fmt.format);
                out[0] = f;
                return null;
            }
        }, new Runnable() {
            @Override public void run() {
                if (out[0] != null && out[0].exists()) {
                    Util.share(ImageEditorActivity.this, out[0]);
                } else {
                    toast("Could not prepare the photo for sharing");
                }
            }
        });
    }

    // ------------------------------------------------------------------
    // Back button
    // ------------------------------------------------------------------

    @Override
    public void onBackPressed() {
        if (mode == EditorView.MODE_CROP) {
            cancelCrop();
            return;
        }
        if (changed && bmp != null) {
            new AlertDialog.Builder(this)
                    .setTitle("Unsaved changes")
                    .setMessage("You changed this photo but did not save it.")
                    .setPositiveButton("Save as new copy", Tap.w(new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) { saveImage(false); }
                    }))
                    .setNeutralButton("Discard", Tap.w(new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            changed = false;
                            finish();
                        }
                    }))
                    .setNegativeButton("Keep editing", null)
                    .show();
            return;
        }
        finish();
    }
}
