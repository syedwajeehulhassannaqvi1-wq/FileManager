package com.wajeeh.filemanager;

import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.media.MediaScannerConnection;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Makes this File Manager a place in the phone's own file chooser: when any app asks for a file,
 * a folder, or a place to save, the list on the left shows "Internal Storage (File Manager)" and
 * "Memory Card (File Manager)". Our own code, no library.
 *
 * - A document address is the full path (see DocPaths): only Internal Storage and the Memory Card
 *   can be reached, never our Trash, and never anything outside through "..".
 * - Needs the All files access; without it no place is listed.
 * - Reading, writing, new file / folder, rename, copy, move and delete are supported.
 */
public class FmDocumentsProvider extends DocumentsProvider {

    private static final String ID_INTERNAL = "internal";
    private static final String ID_SD = "sdcard";

    private static final String[] ROOT_COLUMNS = {
            Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_ICON, Root.COLUMN_SUMMARY, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_MIME_TYPES
    };
    private static final String[] DOC_COLUMNS = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE
    };

    @Override public boolean onCreate() {
        return true;
    }

    private Context ctx() {
        return getContext();
    }

    private String authority() {
        return ctx().getPackageName() + ".documents";
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return ctx().checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private List<File> roots() {
        List<File> r = new ArrayList<File>();
        r.add(Util.internalRoot());
        File sd = Util.sdCardRoot(ctx());
        if (sd != null) r.add(sd);
        return r;
    }

    private File file(String docId) throws FileNotFoundException {
        if (!hasAccess()) throw new FileNotFoundException("All files access is not allowed");
        File f = DocPaths.resolve(docId, roots());
        if (!f.exists()) throw new FileNotFoundException("No such file");
        return f;
    }

    // ------------------------------------------------------------------ places

    @Override
    public Cursor queryRoots(String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        if (!hasAccess()) return c;
        addRoot(c, ID_INTERNAL, "Internal Storage (File Manager)", Util.internalRoot());
        File sd = Util.sdCardRoot(ctx());
        if (sd != null) addRoot(c, ID_SD, "Memory Card (File Manager)", sd);
        return c;
    }

    private void addRoot(MatrixCursor c, String id, String title, File dir) {
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Root.COLUMN_ROOT_ID, id);
        row.add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD);
        row.add(Root.COLUMN_TITLE, title);
        row.add(Root.COLUMN_DOCUMENT_ID, dir.getAbsolutePath());
        row.add(Root.COLUMN_ICON, ctx().getApplicationInfo().icon);
        row.add(Root.COLUMN_SUMMARY, dir.getAbsolutePath());
        row.add(Root.COLUMN_AVAILABLE_BYTES, dir.getFreeSpace());
        row.add(Root.COLUMN_MIME_TYPES, "*/*");
    }

    // ------------------------------------------------------------------ listing

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        File f = file(documentId);
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLUMNS);
        addDoc(c, f);
        return c;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        File dir = file(parentDocumentId);
        if (!dir.isDirectory()) throw new FileNotFoundException("Not a folder");
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC_COLUMNS);
        File[] kids = dir.listFiles();
        if (kids == null) throw new FileNotFoundException("Cannot open this folder");
        for (File k : kids) {
            if (k.getName().equals(Util.TRASH_NAME)) continue;   // our Trash is private
            addDoc(c, k);
        }
        c.setNotificationUri(ctx().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(authority(), dir.getAbsolutePath()));
        return c;
    }

    private void addDoc(MatrixCursor c, File f) {
        boolean dir = f.isDirectory();
        boolean root = DocPaths.isRoot(f, roots());
        File parent = f.getParentFile();
        boolean parentWritable = parent != null && parent.canWrite();
        int flags = 0;
        if (dir) {
            if (f.canWrite()) flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        } else if (f.canWrite()) {
            flags |= Document.FLAG_SUPPORTS_WRITE;
        }
        if (!root && parentWritable) {
            flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME
                    | Document.FLAG_SUPPORTS_MOVE | Document.FLAG_SUPPORTS_REMOVE;
        }
        if (!root) flags |= Document.FLAG_SUPPORTS_COPY;
        String name = f.getName();
        if (root) name = f.equals(Util.internalRoot()) ? "Internal Storage" : "Memory Card";
        MatrixCursor.RowBuilder row = c.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, f.getAbsolutePath());
        row.add(Document.COLUMN_DISPLAY_NAME, name);
        row.add(Document.COLUMN_MIME_TYPE, dir ? Document.MIME_TYPE_DIR : Util.mimeFor(f));
        row.add(Document.COLUMN_FLAGS, flags);
        row.add(Document.COLUMN_SIZE, dir ? null : f.length());
        long m = f.lastModified();
        row.add(Document.COLUMN_LAST_MODIFIED, m > 0 ? m : null);
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        File f = file(documentId);
        return f.isDirectory() ? Document.MIME_TYPE_DIR : Util.mimeFor(f);
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            File p = file(parentDocumentId);
            File d = file(documentId);
            return DocPaths.isInside(p, d);
        } catch (FileNotFoundException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ reading and writing

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        final File f = file(documentId);
        if (f.isDirectory()) throw new FileNotFoundException("This is a folder");
        int m = ParcelFileDescriptor.parseMode(mode);
        boolean write = mode != null && (mode.indexOf('w') >= 0 || mode.indexOf('a') >= 0);
        if (!write) return ParcelFileDescriptor.open(f, m);
        // when the other app closes the file, our screens and the gallery learn about the change
        try {
            return ParcelFileDescriptor.open(f, m, new Handler(Looper.getMainLooper()),
                    new ParcelFileDescriptor.OnCloseListener() {
                        @Override public void onClose(IOException e) {
                            changed(f);
                        }
                    });
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot open: " + e.getMessage());
        }
    }

    private void changed(File f) {
        Util.changeStamp = System.currentTimeMillis();
        try {
            MediaScannerConnection.scanFile(ctx(), new String[]{f.getAbsolutePath()}, null, null);
        } catch (Throwable ignored) {
        }
        File parent = f.getParentFile();
        if (parent != null) {
            try {
                ctx().getContentResolver().notifyChange(
                        DocumentsContract.buildChildDocumentsUri(authority(), parent.getAbsolutePath()), null);
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ new, rename, delete, copy, move

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        File parent = file(parentDocumentId);
        if (!parent.isDirectory() || !parent.canWrite()) throw new FileNotFoundException("Cannot write in this folder");
        String name = DocPaths.safeName(displayName);
        File t;
        try {
            if (Document.MIME_TYPE_DIR.equals(mimeType)) {
                t = Util.uniqueFile(parent, name);
                if (!t.mkdir()) throw new FileNotFoundException("Cannot create the folder");
            } else {
                String ext = mimeType == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
                t = Util.uniqueFile(parent, DocPaths.withExtension(name, ext));
                if (!t.createNewFile()) throw new FileNotFoundException("Cannot create the file");
            }
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot create: " + e.getMessage());
        }
        changed(t);
        return t.getAbsolutePath();
    }

    private File notRoot(String documentId) throws FileNotFoundException {
        File f = file(documentId);
        if (DocPaths.isRoot(f, roots())) throw new FileNotFoundException("A whole storage cannot be changed");
        return f;
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        File f = notRoot(documentId);
        File parent = f.getParentFile();
        if (!Util.deleteRecursive(f)) throw new FileNotFoundException("Cannot delete");
        if (parent != null) changed(parent);
        Util.changeStamp = System.currentTimeMillis();
    }

    @Override
    public void removeDocument(String documentId, String parentDocumentId) throws FileNotFoundException {
        deleteDocument(documentId);
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        File f = notRoot(documentId);
        File t = new File(f.getParentFile(), DocPaths.safeName(displayName));
        if (t.equals(f)) return null;   // same name: the address did not change
        if (t.exists()) throw new FileNotFoundException("A file with this name exists");
        if (!f.renameTo(t)) throw new FileNotFoundException("Cannot rename");
        changed(t);
        return t.getAbsolutePath();
    }

    @Override
    public String copyDocument(String sourceDocumentId, String targetParentDocumentId) throws FileNotFoundException {
        File src = notRoot(sourceDocumentId);
        File dir = file(targetParentDocumentId);
        if (!dir.isDirectory() || !dir.canWrite()) throw new FileNotFoundException("Cannot write in this folder");
        if (src.isDirectory() && DocPaths.isInside(src, dir)) throw new FileNotFoundException("A folder cannot go inside itself");
        File t = Util.uniqueFile(dir, src.getName());
        try {
            Util.copyRecursive(src, t);
        } catch (IOException e) {
            Util.deleteRecursive(t);
            throw new FileNotFoundException("Copy failed: " + e.getMessage());
        }
        changed(t);
        return t.getAbsolutePath();
    }

    @Override
    public String moveDocument(String sourceDocumentId, String sourceParentDocumentId, String targetParentDocumentId)
            throws FileNotFoundException {
        File src = notRoot(sourceDocumentId);
        File dir = file(targetParentDocumentId);
        if (!dir.isDirectory() || !dir.canWrite()) throw new FileNotFoundException("Cannot write in this folder");
        if (src.isDirectory() && DocPaths.isInside(src, dir)) throw new FileNotFoundException("A folder cannot go inside itself");
        File t = Util.uniqueFile(dir, src.getName());
        if (!(src.renameTo(t) || Util.move(src, t))) throw new FileNotFoundException("Move failed");
        Arrivals.mark(t);
        changed(t);
        return t.getAbsolutePath();
    }
}
