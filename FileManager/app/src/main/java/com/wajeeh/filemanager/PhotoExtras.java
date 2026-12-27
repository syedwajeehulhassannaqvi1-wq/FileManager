package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import android.print.*;
import android.print.pdf.PrintedPdfDocument;
import android.widget.Toast;
import java.io.*;

/** Extra actions for one photo. The original file is never changed: results are new files. */
final class PhotoExtras {

    static void convert(final Activity a, final File f, final Runnable done) {
        final String[] names = {"JPEG, best quality", "JPEG, smaller file", "PNG", "WEBP, smaller file"};
        new AlertDialog.Builder(a).setTitle("Save a copy in another format")
                .setItems(names, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, final int w) {
                        Work.run(a, "Converting, please wait...", new Work.Job() {
                            @Override public String run() throws Exception {
                                Bitmap b = upright(f, 0);
                                String end = w < 2 ? ".jpg" : w == 2 ? ".png" : ".webp";
                                int dot = f.getName().lastIndexOf('.');
                                String base = dot > 0 ? f.getName().substring(0, dot) : f.getName();
                                File out = Util.uniqueFile(f.getParentFile(), base + end);
                                if (w < 2) {   // JPEG has no transparency: use white, not black
                                    Bitmap flat = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
                                    Canvas c = new Canvas(flat);
                                    c.drawColor(Color.WHITE);
                                    c.drawBitmap(b, 0, 0, null);
                                    b = flat;
                                }
                                boolean ok = false;
                                try (OutputStream os = new FileOutputStream(out)) {
                                    ok = b.compress(w < 2 ? Bitmap.CompressFormat.JPEG : w == 2
                                            ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.WEBP,
                                            w == 0 ? 95 : 75, os);
                                } finally {
                                    if (!ok) out.delete();
                                }
                                if (!ok) throw new IOException("The picture could not be written");
                                changed(a, out);
                                return "Saved: " + out.getName() + ", " + Util.humanSize(out.length());
                            }
                        }, done);
                    }
                })).setNegativeButton("Close", null).show();
    }

    static void removeLocation(Activity a, File f, Runnable done) {
        exifCopy(a, f, "-no-location", new String[]{"GPSLatitude", "GPSLatitudeRef", "GPSLongitude",
                "GPSLongitudeRef", "GPSAltitude", "GPSAltitudeRef", "GPSDateStamp", "GPSTimeStamp",
                "GPSProcessingMethod"}, null, done);
    }

    static void editDate(final Activity a, final File f, final Runnable done) {
        if (!isJpeg(a, f)) return;
        String now = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                .format(new java.util.Date(f.lastModified()));
        FileOps.prompt(a, "Date taken (year-month-day hour:minute)", "2026-12-24 18:30", now, false,
                new FileOps.Input() {
                    @Override public void ok(String s) {
                        java.text.SimpleDateFormat in = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US);
                        in.setLenient(false);
                        try {
                            String v = new java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
                                    .format(in.parse(s.trim()));
                            exifCopy(a, f, "-new-date", new String[]{"DateTime", "DateTimeOriginal"}, v, done);
                        } catch (java.text.ParseException e) {
                            toast(a, "The date is not correct. Example: 2026-12-24 18:30");
                        }
                    }
                }, null);
    }

    private static boolean isJpeg(Activity a, File f) {
        String e = Util.ext(f.getName()).toLowerCase(java.util.Locale.US);
        if (e.equals("jpg") || e.equals("jpeg")) return true;
        toast(a, "This works only for JPEG photos");
        return false;
    }

    private static void exifCopy(final Activity a, final File f, final String mark, final String[] tags,
                                 final String value, Runnable done) {
        if (!isJpeg(a, f)) return;
        Work.run(a, "Please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                String n = f.getName();
                int dot = n.lastIndexOf('.');
                File out = Util.uniqueFile(f.getParentFile(), n.substring(0, dot) + mark + n.substring(dot));
                boolean ok = false;
                try {
                    try (InputStream in = new FileInputStream(f); OutputStream os = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536];
                        for (int r; (r = in.read(buf)) > 0; ) os.write(buf, 0, r);
                    }
                    ExifInterface x = new ExifInterface(out.getAbsolutePath());
                    for (String t : tags) x.setAttribute(t, value);
                    x.saveAttributes();
                    ok = true;
                } finally {
                    if (!ok) out.delete();
                }
                changed(a, out);
                return "Saved a new copy: " + out.getName();
            }
        }, done);
    }

    static void setAs(Activity a, File f) {
        try {
            Intent i = new Intent(Intent.ACTION_ATTACH_DATA);
            i.setDataAndType(FmFileProvider.getUriForFile(a, f), "image/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(Intent.createChooser(i, "Set picture as"));
        } catch (Throwable t) {
            Logger.log("set as failed", t);
            toast(a, "No app on this phone can do that");
        }
    }

    static void copyPicture(Activity a, File f) {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newUri(a.getContentResolver(), f.getName(),
                    FmFileProvider.getUriForFile(a, f)));
            toast(a, "Picture copied");
        } catch (Throwable t) {
            Logger.log("copy picture failed", t);
            toast(a, "The picture could not be copied");
        }
    }

    static void print(final Activity a, final File f) {
        PrintManager pm = (PrintManager) a.getSystemService(Context.PRINT_SERVICE);
        if (pm == null) {
            toast(a, "Printing is not available");
            return;
        }
        pm.print(f.getName(), new PrintDocumentAdapter() {
            private PrintAttributes paper;

            @Override public void onLayout(PrintAttributes old, PrintAttributes now, CancellationSignal stop,
                                           LayoutResultCallback cb, Bundle extra) {
                paper = now;
                if (stop.isCanceled()) cb.onLayoutCancelled();
                else cb.onLayoutFinished(new PrintDocumentInfo.Builder(f.getName())
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO).setPageCount(1).build(), true);
            }

            @Override public void onWrite(PageRange[] pages, ParcelFileDescriptor to, CancellationSignal stop,
                                          WriteResultCallback cb) {
                PrintedPdfDocument doc = new PrintedPdfDocument(a, paper);
                try {
                    Bitmap b = upright(f, 2400);
                    PdfDocument.Page p = doc.startPage(0);
                    RectF area = new RectF(p.getInfo().getContentRect());
                    Matrix m = new Matrix();
                    m.setRectToRect(new RectF(0, 0, b.getWidth(), b.getHeight()), area, Matrix.ScaleToFit.CENTER);
                    p.getCanvas().drawBitmap(b, m, new Paint(Paint.FILTER_BITMAP_FLAG));
                    doc.finishPage(p);
                    doc.writeTo(new FileOutputStream(to.getFileDescriptor()));
                    cb.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
                } catch (Throwable t) {
                    Logger.log("print failed", t);
                    cb.onWriteFailed("This picture could not be printed");
                } finally {
                    doc.close();
                }
            }
        }, null);
    }

    /** Turns by a small angle and cuts off the empty corners; the shape of the photo stays the same. */
    static Bitmap straighten(Bitmap src, float degrees) {
        double r = Math.toRadians(Math.abs(degrees));
        int w = src.getWidth(), h = src.getHeight();
        double keep = 1 / (Math.cos(r) + Math.max((double) w / h, (double) h / w) * Math.sin(r));
        Matrix m = new Matrix();
        m.postRotate(degrees);
        Bitmap turned = Bitmap.createBitmap(src, 0, 0, w, h, m, true);
        int nw = Math.max(1, (int) (w * keep)), nh = Math.max(1, (int) (h * keep));
        return Bitmap.createBitmap(turned, (turned.getWidth() - nw) / 2, (turned.getHeight() - nh) / 2, nw, nh);
    }

    /** The picture the right way up; max = 0 keeps the full size. */
    static Bitmap upright(File f, int max) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        if (max > 0) {
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > max) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
        }
        try {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (b == null) throw new IOException("This picture cannot be read");
            int turn = new ExifInterface(f.getAbsolutePath()).getAttributeInt("Orientation", 1);
            Matrix m = new Matrix();
            if (turn == 2) m.postScale(-1, 1);
            else if (turn == 3) m.postRotate(180);
            else if (turn == 4) m.postScale(1, -1);
            else if (turn == 5) { m.postRotate(90); m.postScale(-1, 1); }
            else if (turn == 6) m.postRotate(90);
            else if (turn == 7) { m.postRotate(270); m.postScale(-1, 1); }
            else if (turn == 8) m.postRotate(270);
            return m.isIdentity() ? b : Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        } catch (OutOfMemoryError e) {
            throw new IOException("Not enough memory for this picture");
        }
    }

    private static void changed(Context c, File out) {
        Util.changeStamp = System.currentTimeMillis();
        android.media.MediaScannerConnection.scanFile(c, new String[]{out.getAbsolutePath()}, null, null);
    }

    private static void toast(Context c, String s) {
        DetailLog.toast(DetailLog.IMAGE, c, s, Toast.LENGTH_LONG).show();
    }
}
