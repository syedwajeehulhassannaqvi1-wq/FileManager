package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Context;
import android.util.Xml;
import android.widget.Toast;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads the text of Word (.docx) and OpenDocument (.odt) files and shows it in the text viewer. */
public final class DocConverter {

    private DocConverter() {
    }

    private static final long MAX_CHARS = 20L * 1024 * 1024;

    /** Opens the document text in the text viewer. */
    public static void open(final Context c, final File doc) {
        if (c instanceof Activity) {
            final File[] out = new File[1];
            Work.run((Activity) c, "Reading the document, please wait...", new Work.Job() {
                @Override public String run() throws Exception {
                    out[0] = toTextFile(c, doc);
                    return null;
                }
            }, new Runnable() {
                @Override public void run() {
                    if (out[0] != null) show(c, out[0]);
                }
            });
        } else {
            try {
                show(c, toTextFile(c, doc));
            } catch (Throwable t) {
                Logger.log("Document read error", t);
                DetailLog.toast(DetailLog.DOCS, c, "Cannot read this document", Toast.LENGTH_LONG).show();
            }
        }
    }

    private static void show(Context c, File txt) {
        android.content.Intent i = new android.content.Intent(c, TextViewerActivity.class);
        i.putExtra("path", txt.getAbsolutePath());
        c.startActivity(i);
    }

    /** Writes the text of the document to a temporary .txt file and returns it. */
    static File toTextFile(Context c, File doc) throws IOException {
        File dir = new File(c.getCacheDir(), "documents");
        if (!dir.exists()) dir.mkdirs();
        File out = Util.uniqueFile(dir, doc.getName() + ".txt");
        String e = Util.ext(doc.getName());
        ZipFile zf = new ZipFile(doc);
        Writer w = null;
        boolean ok = false;
        try {
            w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out), "UTF-8"));
            if (e.equals("docx")) {
                ZipEntry ze = zf.getEntry("word/document.xml");
                if (ze == null) throw new IOException("This is not a Word document");
                readDocx(zf.getInputStream(ze), w);
            } else {
                ZipEntry ze = zf.getEntry("content.xml");
                if (ze == null) throw new IOException("This is not an OpenDocument text file");
                readOdt(zf.getInputStream(ze), w);
            }
            w.close();
            w = null;
            ok = true;
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("Cannot read the document: " + ex.getMessage());
        } finally {
            if (w != null) {
                try {
                    w.close();
                } catch (Throwable ignored) {
                }
            }
            try {
                zf.close();
            } catch (Throwable ignored) {
            }
            if (!ok) out.delete();
        }
        return out;
    }

    /** Text of a .docx / .odt read straight from a stream (a file of another app); nothing is written to disk. */
    static String readText(InputStream raw, String ext) throws IOException {
        String want = ext.equals("docx") ? "word/document.xml" : "content.xml";
        java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(raw);
        try {
            ZipEntry ze;
            while ((ze = zin.getNextEntry()) != null) {
                if (ze.getName().equals(want)) {
                    java.io.StringWriter w = new java.io.StringWriter();
                    try {
                        if (ext.equals("docx")) readDocx(zin, w);
                        else readOdt(zin, w);
                    } catch (IOException ex) {
                        throw ex;
                    } catch (Exception ex) {
                        throw new IOException("Cannot read the document: " + ex.getMessage());
                    }
                    return w.toString();
                }
            }
        } finally {
            try {
                zin.close();
            } catch (Throwable ignored) {
            }
        }
        throw new IOException(ext.equals("docx") ? "This is not a Word document"
                : "This is not an OpenDocument text file");
    }

    private static void readDocx(InputStream in, Writer w) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(in, null);
        long chars = 0;
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT && chars < MAX_CHARS) {
            if (ev == XmlPullParser.START_TAG) {
                String n = p.getName();
                if (n.equals("w:t")) {
                    String t = p.nextText();
                    w.write(t);
                    chars += t.length();
                } else if (n.equals("w:tab")) {
                    w.write('\t');
                } else if (n.equals("w:br") || n.equals("w:cr")) {
                    w.write('\n');
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String n = p.getName();
                if (n.equals("w:p")) w.write('\n');
                else if (n.equals("w:tc")) w.write('\t');
            }
            ev = p.next();
        }
    }

    private static void readOdt(InputStream in, Writer w) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(in, null);
        long chars = 0;
        int depth = 0;   // inside a paragraph or heading
        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT && chars < MAX_CHARS) {
            if (ev == XmlPullParser.START_TAG) {
                String n = p.getName();
                if (n.equals("text:p") || n.equals("text:h")) {
                    depth++;
                } else if (n.equals("text:tab")) {
                    w.write('\t');
                } else if (n.equals("text:line-break")) {
                    w.write('\n');
                } else if (n.equals("text:s")) {
                    int cnt = 1;
                    try {
                        String v = p.getAttributeValue(null, "text:c");
                        if (v != null) cnt = Math.max(1, Math.min(200, Integer.parseInt(v.trim())));
                    } catch (NumberFormatException ignored) {
                    }
                    for (int i = 0; i < cnt; i++) w.write(' ');
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String n = p.getName();
                if (n.equals("text:p") || n.equals("text:h")) {
                    if (depth > 0) depth--;
                    w.write('\n');
                } else if (n.equals("table:table-cell")) {
                    w.write('\t');
                }
            } else if (ev == XmlPullParser.TEXT && depth > 0) {
                String t = p.getText();
                w.write(t);
                chars += t.length();
            }
            ev = p.next();
        }
    }
}
