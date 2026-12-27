package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * Lets other apps (and the phone's "Open with" list) use this File Manager.
 *
 * - A file sent by another app (content://) is opened with the one-time read permission that the
 *   other app gives us. This needs NO storage permission at all.
 * - Audio and video are never copied: the address is passed straight to the player.
 * - PDF, text, Word / OpenDocument and pictures are not copied either: our viewers read them
 *   straight from the address, so nothing is left on the device when the screen is closed.
 * - Only archives (zip, 7z ...) need a real file to extract from; they are copied once to the
 *   private cache; the copy is deleted after extracting, and anything left over is removed when the app starts again.
 * - Folders, "show downloads" and file:// addresses read the device storage, so only these need
 *   the All files access.
 */
public class ExternalOpenActivity extends Activity {

    private static final long SPACE_MARGIN = 32L * 1024 * 1024;       // keep this much free after copying
    private static final int MAX_NAME = 120;

    private File result;           // private copy of a file from another app
    private boolean playDirect;    // audio / video: no copy, the player reads the address
    private String viewKind;       // "pdf", "text", "doc", "image": no copy, our viewer reads the address
    private String foundName;
    private String foundMime;
    private String inType;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        String act = in.getAction();
        Uri data = in.getData();
        String type = in.getType();
        inType = type;
        Logger.log("External open: " + data + " type " + type);

        if ("android.intent.action.VIEW_DOWNLOADS".equals(act)) {
            if (!requireAccess()) return;
            Intent d = new Intent(this, BrowserActivity.class);
            d.putExtra("path", Util.downloadsDir().getAbsolutePath());
            d.putExtra("title", "Download");
            startActivity(d);
            finish();
            return;
        }

        boolean browse = "android.provider.action.BROWSE".equals(act);
        boolean folderType = browse || type != null && (type.equals("resource/folder")
                || type.equals("vnd.android.document/directory") || type.equals("inode/directory"));

        if (folderType) {
            if (!requireAccess()) return;
            File local = data == null ? null : localFile(data);
            if (local == null || !local.isDirectory()) {
                if (data == null) {
                    // no place was named: show the home screen, where Internal Storage and SD Card can be chosen
                    startActivity(new Intent(this, MainActivity.class));
                    finish();
                    return;
                }
                local = Util.internalRoot();
            }
            openFolder(local);
            finish();
            return;
        }

        if (data == null) {
            DetailLog.toast(DetailLog.FILES, this, "No file to open", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        String scheme = data.getScheme();
        if ("file".equals(scheme)) {
            // a path on the device: needs All files access
            if (!requireAccess()) return;
            File f = localFile(data);
            if (f == null) {
                DetailLog.toast(DetailLog.FILES, this, "Cannot open this file", Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            if (!openLocal(f, false)) finish();
            return;
        }

        if ("content".equals(scheme)) {
            // if we may read the whole storage and the address points to a real path, open that path
            // (editing in place); otherwise use the permission the sender gave us for this one file
            File local = hasAccess() ? localFile(data) : null;
            if (local != null) {
                if (!openLocal(local, false)) finish();
                return;
            }
            openFromContent(data, type);
            return;
        }

        DetailLog.toast(DetailLog.FILES, this, "Cannot open this file", Toast.LENGTH_LONG).show();
        finish();
    }

    // ------------------------------------------------------------------ permission

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /** Folders and paths need the storage permission; if it is missing, send the person to the main screen. */
    private boolean requireAccess() {
        if (hasAccess()) return true;
        DetailLog.toast(DetailLog.FILES, this, "Please allow All files access for File Manager, then try again",
                Toast.LENGTH_LONG).show();
        startActivity(new Intent(this, MainActivity.class));
        finish();
        return false;
    }

    // ------------------------------------------------------------------ files from other apps

    private void openFromContent(final Uri u, final String mime) {
        Work.run(this, "Opening the file, please wait...", new Work.Job() {
            @Override public String run() throws Exception {
                String[] meta = queryName(u);
                long size = querySize(u);
                String m = resolveMime(u, mime);
                String name = cleanName(meta[0] != null ? meta[0] : u.getLastPathSegment(), m);
                foundMime = m;
                foundName = name;
                if (isMedia(name, m)) {
                    playDirect = true;      // no copy for big audio / video files
                    foundMime = mediaType(name, m);
                    return null;
                }
                String kind = viewerKind(name, m);
                if (kind == null) return "This file type cannot be opened here";
                foundName = name;
                if (kind.equals("archive")) {
                    result = copyToCache(u, name, size);   // extracting needs a real file
                } else {
                    viewKind = kind;                        // read directly, no copy
                }
                return null;
            }
        }, new Runnable() {
            @Override public void run() {
                if (playDirect) {
                    playUri(u, foundMime);
                    finish();
                } else if (viewKind != null) {
                    openViewer(u, viewKind);
                    finish();
                } else if (result != null) {
                    if (!openLocal(result, true)) finish();
                } else {
                    finish();   // the reason was already shown by the job
                }
            }
        });
    }

    /** Hands an audio / video address to our player. The read permission of the sender is passed on. */
    private void playUri(Uri u, String mime) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.setDataAndType(u, mime);
        i.putExtra(ExternalSave.EXTRA_FROM_EXTERNAL, true);   // Back offers Save; playing goes on with the screen off
        i.putExtra(ExternalSave.EXTRA_NAME, foundName);
        i.setClipData(ClipData.newRawUri("", u));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }

    private String[] queryName(Uri u) {
        String[] out = new String[]{null};
        Cursor c = null;
        try {
            c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && !c.isNull(idx)) out[0] = c.getString(idx);
            }
        } catch (Throwable t) {
            Logger.log("Name query failed for " + u, t);
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    private long querySize(Uri u) {
        Cursor c = null;
        try {
            c = getContentResolver().query(u, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Throwable t) {
            Logger.log("Size query failed for " + u, t);
        } finally {
            if (c != null) c.close();
        }
        return -1;
    }

    private String resolveMime(Uri u, String intentType) {
        if (usefulMime(intentType)) return intentType;
        try {
            String t = getContentResolver().getType(u);
            if (usefulMime(t)) return t;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean usefulMime(String t) {
        return t != null && t.length() > 0 && !t.equals("*/*") && !t.equals("application/octet-stream");
    }

    /**
     * A safe file name for the private cache: no folders, no control characters, no leading dots
     * (so "..", "." and hidden names are impossible), a limited length and, when the name has no
     * ending, the ending that belongs to the MIME type.
     */
    static String cleanName(String raw, String mime) {
        String n = raw == null ? "" : raw;
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        n = n.replaceAll("^[.\\s]+", "").trim();
        if (n.length() == 0) n = "file";
        if (n.length() > MAX_NAME) {
            String e = Util.ext(n);
            if (e.length() > 0 && e.length() <= 10) {
                n = n.substring(0, MAX_NAME - e.length() - 1) + "." + e;
            } else {
                n = n.substring(0, MAX_NAME);
            }
        }
        if (Util.ext(n).length() == 0 && usefulMime(mime)) {
            String e = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (e != null && e.length() > 0) n = n + "." + e;
        }
        return n;
    }

    private static boolean isMedia(String name, String mime) {
        String e = Util.ext(name).toLowerCase(Locale.ROOT);
        if (Util.AUDIO.contains(e) || Util.VIDEO.contains(e)) return true;
        return mime != null && (mime.startsWith("audio/") || mime.startsWith("video/")
                || mime.equals("application/ogg") || mime.equals("application/x-ogg"));
    }

    /** audio/... or video/... for the player, from the type if it is one, otherwise from the file ending. */
    private static String mediaType(String name, String mime) {
        if (mime != null && (mime.startsWith("audio/") || mime.startsWith("video/"))) return mime;
        String e = Util.ext(name).toLowerCase(Locale.ROOT);
        if (Util.VIDEO.contains(e)) return "video/*";
        return "audio/*";   // audio endings, application/ogg and the like
    }

    /**
     * What our own screens can do with the file, decided from name and type before anything is read:
     * "pdf", "doc" (Word / OpenDocument text), "image", "archive", "text", or null if we cannot show it.
     */
    private static String viewerKind(String name, String mime) {
        File probe = new File(name);   // only the ending is looked at; nothing is read
        String e = Util.ext(name).toLowerCase(Locale.ROOT);
        if (e.equals("pdf") || "application/pdf".equals(mime)) return "pdf";
        if (Util.isDocument(probe)) return "doc";
        if (Util.isImage(probe) || (mime != null && mime.startsWith("image/"))) return "image";
        if (ArchiveUtil.kind(name) != null) return "archive";
        if (Util.isViewableText(probe) || (mime != null && mime.startsWith("text/"))) return "text";
        return null;
    }

    /** Opens one of our viewers on the address of the other app's file. The read permission is passed on. */
    private void openViewer(Uri u, String kind) {
        Class<?> cls = kind.equals("pdf") ? PdfViewerActivity.class
                : kind.equals("image") ? ExternalPictureActivity.class
                : TextViewerActivity.class;   // "text" and "doc" (Word / OpenDocument shown as text)
        Intent i = new Intent(this, cls);
        i.setData(u);
        i.putExtra("name", foundName);
        i.putExtra(ExternalSave.EXTRA_FROM_EXTERNAL, true);   // Back offers Save; reading goes on with the screen off
        i.setClipData(ClipData.newRawUri("", u));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }

    private File copyToCache(Uri u, String name, long size) throws Exception {
        File dir = new File(getCacheDir(), "opened");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot prepare the temporary folder");
        if (size > 0 && dir.getUsableSpace() < size + SPACE_MARGIN) {
            throw new IOException("Not enough free space to open this file");
        }
        File out = Util.uniqueFile(dir, name);
        // never leave the private folder, whatever the sender called the file
        String root = dir.getCanonicalPath() + File.separator;
        if (!out.getCanonicalPath().startsWith(root)) throw new IOException("Bad file name");

        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new FileNotFoundException("The other app did not give the file");
        boolean ok = false;
        FileOutputStream fo = new FileOutputStream(out);
        try {
            Util.copyStream(in, fo);
            ok = true;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            fo.close();
            if (!ok) out.delete();   // no half copies
        }
        return out;
    }

    // ------------------------------------------------------------------ opening

    private void openFolder(File dir) {
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra("path", dir.getAbsolutePath());
        File sd = Util.sdCardRoot(this);
        i.putExtra("title", dir.equals(Util.internalRoot()) ? "Internal Storage"
                : (sd != null && dir.equals(sd)) ? "SD Card" : dir.getName());
        startActivity(i);
    }

    /** Only files our own screens can show; everything else is refused so we never loop back to ourselves. */
    private boolean openLocal(File f, boolean fromCache) {
        if (f.isDirectory()) {
            openFolder(f);
            return false;
        }
        if (ArchiveUtil.isArchive(f)) {
            // archives: ask how to extract; the activity stays alive until the person has chosen
            File dest = fromCache ? Util.downloadsDir() : f.getParentFile();
            FileOps.archiveChoice(this, f, dest, new FileOps.ExtractDone() {
                @Override public void done(File outDir) {
                    if (outDir != null) {
                        openFolder(outDir);
                        if (fromCache) f.delete();   // extracted: the temporary archive copy is not needed any more
                    }
                    finish();
                }
            });
            return true;
        }
        if (Util.isAudio(f) || Util.isVideo(f)) {
            startLocalViewer(PlayerActivity.class, f, true, fromCache);
        } else if (Util.ext(f.getName()).equals("pdf")) {
            startLocalViewer(PdfViewerActivity.class, f, false, fromCache);
        } else if (Util.isViewableText(f)) {
            startLocalViewer(TextViewerActivity.class, f, false, fromCache);
        } else if (Util.isDocument(f) || Util.isImage(f)) {
            Util.openFile(this, f);
        } else if (inType != null && inType.startsWith("text/")) {
            startLocalViewer(TextViewerActivity.class, f, false, fromCache);   // a text file whose name has no known ending
        } else {
            DetailLog.toast(DetailLog.FILES, this, "This file type cannot be opened here", Toast.LENGTH_LONG).show();
        }
        return false;
    }

    /**
     * Opens one of our screens on a file that has a real path, and marks it as "opened from another app"
     * (Back then offers Save, and the work goes on with the screen off). Audio / video get the address,
     * PDF and text get the path, like the normal way of opening them.
     */
    private void startLocalViewer(Class<?> cls, File f, boolean byAddress, boolean tempCopy) {
        Intent i = new Intent(this, cls);
        if (byAddress) i.setData(Uri.fromFile(f));
        else i.putExtra("path", f.getAbsolutePath());
        if (!tempCopy) {
            i.putExtra(ExternalSave.EXTRA_FROM_EXTERNAL, true);
            i.putExtra(ExternalSave.EXTRA_NAME, f.getName());
        }
        startActivity(i);
    }

    // ------------------------------------------------------------------ paths

    /** Only real storage (internal and SD card) may be opened by path; our private folders never. */
    private static boolean insideStorage(File f) {
        try {
            String p = f.getCanonicalPath();
            String e = Environment.getExternalStorageDirectory().getCanonicalPath();
            return p.equals(e) || p.startsWith(e + "/") || p.startsWith("/storage/");
        } catch (IOException x) {
            return false;
        }
    }

    private File checked(File f) {
        return f != null && f.exists() && insideStorage(f) ? f : null;
    }

    private File localFile(Uri u) {
        try {
            if ("file".equals(u.getScheme()) && u.getPath() != null) {
                return checked(new File(u.getPath()));
            }
            if ("content".equals(u.getScheme())) {
                String auth = u.getAuthority();
                String id = null;
                if ((getPackageName() + ".documents").equals(auth)) {
                    // our own place in the file chooser: the address is the full path
                    String own = DocumentsContract.isDocumentUri(this, u) ? DocumentsContract.getDocumentId(u)
                            : (DocumentsContract.isTreeUri(u) ? DocumentsContract.getTreeDocumentId(u) : null);
                    return own == null ? null : checked(new File(own));
                }
                if ("com.android.externalstorage.documents".equals(auth)) {
                    if (DocumentsContract.isDocumentUri(this, u)) {
                        id = DocumentsContract.getDocumentId(u);
                    } else if (DocumentsContract.isTreeUri(u)) {
                        id = DocumentsContract.getTreeDocumentId(u);
                    } else {
                        // the address of a whole storage: content://...externalstorage.documents/root/primary
                        java.util.List<String> seg = u.getPathSegments();
                        if (seg.size() >= 2 && "root".equals(seg.get(0))) id = seg.get(1);
                    }
                } else if ("com.android.providers.downloads.documents".equals(auth)
                        && DocumentsContract.isDocumentUri(this, u)) {
                    String d = DocumentsContract.getDocumentId(u);
                    if (d != null && d.startsWith("raw:")) {
                        return checked(new File(d.substring(4)));
                    }
                }
                if (id != null) {
                    int c = id.indexOf(':');
                    String vol = c < 0 ? id : id.substring(0, c);
                    String rel = c < 0 ? "" : id.substring(c + 1);
                    File base;
                    if (vol.equals("primary")) base = Util.internalRoot();
                    else if (vol.equals("home")) base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
                    else base = new File("/storage/" + vol);
                    return checked(rel.length() == 0 ? base : new File(base, rel));
                }
            }
        } catch (Throwable t) {
            Logger.log("localFile error for " + u, t);
        }
        return null;
    }
}
