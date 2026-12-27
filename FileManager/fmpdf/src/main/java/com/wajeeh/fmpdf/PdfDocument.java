package com.wajeeh.fmpdf;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An open PDF file: finds the objects (cross reference table or stream, object streams, and a rebuild when the table is
 * damaged), takes care of the password and decryption, and gives the pages. Written from the PDF specification.
 */
public final class PdfDocument implements Closeable {

    private static final class Entry {
        final int type;   // 0 free, 1 in the file, 2 inside an object stream
        final long a;     // type 1: offset. type 2: number of the object stream
        final int b;      // type 1: generation. type 2: index inside the object stream

        Entry(int type, long a, int b) {
            this.type = type;
            this.a = a;
            this.b = b;
        }
    }

    private ByteBuffer buf;
    private RandomAccessFile raf;
    private int headerOffset = 0;
    private final Map<Integer, Entry> xref = new HashMap<Integer, Entry>();
    private PdfDict trailer;
    private PdfSecurity security;
    private int encryptObjNum = -1;
    private boolean rebuilt = false;
    private String password = "";
    private final Map<Integer, Object> cache = new HashMap<Integer, Object>();
    private final Map<Integer, Map<Integer, Object>> objStmCache = new HashMap<Integer, Map<Integer, Object>>();
    private List<PdfDict> pages;

    private PdfDocument() {
    }

    // ------------------------------------------------------------------ opening

    /** Opens a file. password: "" when there is none. Throws PdfPasswordException when it is needed or wrong. */
    public static PdfDocument open(File f, String password) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            FileChannel ch = r.getChannel();
            long len = ch.size();
            if (len > Integer.MAX_VALUE) throw new PdfException("This PDF file is too big");
            if (len < 8) throw new PdfException("This is not a PDF file");
            PdfDocument d = new PdfDocument();
            d.raf = r;
            d.buf = ch.map(FileChannel.MapMode.READ_ONLY, 0, len);
            d.load(password == null ? "" : password);
            return d;
        } catch (IOException e) {
            r.close();
            throw e;
        } catch (RuntimeException e) {
            r.close();
            throw new PdfException("This PDF could not be read: " + e);
        }
    }

    public static PdfDocument open(byte[] data, String password) throws IOException {
        PdfDocument d = new PdfDocument();
        d.buf = ByteBuffer.wrap(data);
        try {
            d.load(password == null ? "" : password);
        } catch (RuntimeException e) {
            throw new PdfException("This PDF could not be read: " + e);
        }
        return d;
    }

    @Override public void close() throws IOException {
        cache.clear();
        objStmCache.clear();
        buf = null;
        if (raf != null) {
            raf.close();
            raf = null;
        }
    }

    private void load(String pw) throws IOException {
        password = pw;
        headerOffset = findHeader();
        boolean ok;
        try {
            readXrefChain();
            ok = trailer != null && trailer.get("Root") != null;
            if (ok) {
                setupSecurity();
                ok = rootOk();
            }
        } catch (PdfPasswordException e) {
            throw e;
        } catch (IOException e) {
            ok = false;
        } catch (RuntimeException e) {
            ok = false;
        }
        if (!ok) {
            security = null;
            rebuild();
            if (!rootOk()) throw new PdfException("This file is not a readable PDF");
        }
    }

    private int findHeader() {
        int n = Math.min(buf.limit() - 5, 1024);
        for (int i = 0; i < n; i++) {
            if (buf.get(i) == '%' && buf.get(i + 1) == 'P' && buf.get(i + 2) == 'D' && buf.get(i + 3) == 'F' && buf.get(i + 4) == '-') return i;
        }
        return 0;
    }

    private boolean rootOk() {
        PdfDict root = asDict(trailer == null ? null : trailer.get("Root"));
        if (root == null) return false;
        return asDict(root.get("Pages")) != null;
    }

    private boolean startsWith(int at, String s) {
        if (at < 0 || at + s.length() > buf.limit()) return false;
        for (int i = 0; i < s.length(); i++) if ((buf.get(at + i) & 0xFF) != s.charAt(i)) return false;
        return true;
    }

    // ------------------------------------------------------------------ cross reference

    private long findStartXref() throws PdfException {
        int end = buf.limit();
        int from = Math.max(0, end - 4096);
        for (int i = end - 9; i >= from; i--) {
            if (startsWith(i, "startxref")) {
                PdfParser p = new PdfParser(buf, i + 9);
                Object o = p.nextToken();
                if (o instanceof Long) return (Long) o;
                break;
            }
        }
        throw new PdfException("The end of the PDF file is missing");
    }

    private void readXrefChain() throws IOException {
        long pos = findStartXref();
        Set<Long> seen = new HashSet<Long>();
        PdfDict first = null;
        while (pos >= 0 && seen.add(pos)) {
            int at = (int) (pos + headerOffset);
            PdfParser p = new PdfParser(buf, at);
            p.skipWs();
            PdfDict tr;
            if (startsWith(p.pos, "xref")) {
                p.pos += 4;
                tr = readXrefTable(p);
                Object stm = tr.get("XRefStm");
                if (stm instanceof Long && seen.add((Long) stm)) readXrefStream((int) (((Long) stm) + headerOffset));
            } else {
                tr = readXrefStream(p.pos);
            }
            if (first == null) {
                first = tr;
            } else {
                for (Map.Entry<String, Object> e : tr.entrySet()) {
                    if (!first.containsKey(e.getKey())) first.put(e.getKey(), e.getValue());
                }
            }
            Object prev = tr.get("Prev");
            pos = prev instanceof Number ? ((Number) prev).longValue() : -1;
        }
        if (first == null) throw new PdfException("No cross reference table found");
        trailer = first;
    }

    private PdfDict readXrefTable(PdfParser p) throws PdfException {
        while (true) {
            p.skipWs();
            if (startsWith(p.pos, "trailer")) {
                p.pos += 7;
                Object o = p.nextObject();
                if (o instanceof PdfDict) return (PdfDict) o;
                throw new PdfException("Damaged trailer");
            }
            Object a = p.nextToken();
            Object b = p.nextToken();
            if (!(a instanceof Long) || !(b instanceof Long)) throw new PdfException("Damaged cross reference table");
            long start = (Long) a;
            long count = (Long) b;
            for (long i = 0; i < count; i++) {
                Object off = p.nextToken();
                Object gen = p.nextToken();
                Object kind = p.nextToken();
                if (!(off instanceof Long) || !(gen instanceof Long) || !(kind instanceof PdfParser.Op)) {
                    throw new PdfException("Damaged cross reference table");
                }
                int num = (int) (start + i);
                String k = ((PdfParser.Op) kind).name;
                if (!xref.containsKey(num)) {
                    if (k.equals("n")) xref.put(num, new Entry(1, (Long) off, (int) ((Long) gen).longValue()));
                    else xref.put(num, new Entry(0, 0, 0));
                }
            }
        }
    }

    private PdfDict readXrefStream(int at) throws IOException {
        Object[] o = readIndirectAt(at, false);
        if (o == null || !(o[2] instanceof PdfStream)) throw new PdfException("Damaged cross reference stream");
        PdfStream s = (PdfStream) o[2];
        byte[] data = PdfFilters.decode(rawBytes(s, false), this, s.dict, false);
        List<?> w = s.dict.get("W") instanceof List ? (List<?>) s.dict.get("W") : null;
        if (w == null || w.size() < 3) throw new PdfException("Damaged cross reference stream");
        int w1 = ((Number) w.get(0)).intValue(), w2 = ((Number) w.get(1)).intValue(), w3 = ((Number) w.get(2)).intValue();
        long size = s.dict.get("Size") instanceof Number ? ((Number) s.dict.get("Size")).longValue() : 0;
        List<Long> index = new ArrayList<Long>();
        if (s.dict.get("Index") instanceof List) {
            for (Object x : (List<?>) s.dict.get("Index")) index.add(((Number) x).longValue());
        } else {
            index.add(0L);
            index.add(size);
        }
        int rowLen = w1 + w2 + w3;
        if (rowLen <= 0) throw new PdfException("Damaged cross reference stream");
        int ip = 0;
        for (int k = 0; k + 1 < index.size(); k += 2) {
            long start = index.get(k), count = index.get(k + 1);
            for (long i = 0; i < count; i++) {
                if (ip + rowLen > data.length) break;
                long t = w1 == 0 ? 1 : field(data, ip, w1);
                long f2 = field(data, ip + w1, w2);
                long f3 = field(data, ip + w1 + w2, w3);
                ip += rowLen;
                int num = (int) (start + i);
                if (xref.containsKey(num)) continue;
                if (t == 1) xref.put(num, new Entry(1, f2, (int) f3));
                else if (t == 2) xref.put(num, new Entry(2, f2, (int) f3));
                else xref.put(num, new Entry(0, 0, 0));
            }
        }
        return s.dict;
    }

    private static long field(byte[] d, int at, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v = (v << 8) | (d[at + i] & 0xFF);
        return v;
    }

    // ------------------------------------------------------------------ reading objects

    /** Reads "num gen obj ... endobj" at a position. Returns {num, gen, value} or null when there is no object there. */
    private Object[] readIndirectAt(int at, boolean resolveLength) {
        if (at < 0 || at >= buf.limit()) return null;
        PdfParser p = new PdfParser(buf, at);
        Object a = p.nextToken();
        Object b = p.nextToken();
        Object c = p.nextToken();
        if (!(a instanceof Long) || !(b instanceof Long) || !(c instanceof PdfParser.Op) || !((PdfParser.Op) c).name.equals("obj")) return null;
        int num = (int) ((Long) a).longValue();
        int gen = (int) ((Long) b).longValue();
        Object v = p.nextObject();
        if (v instanceof PdfParser.Op || v == PdfParser.EOF) v = null;
        if (v == PdfParser.NULL) v = null;
        if (v instanceof PdfDict) {
            p.skipWs();
            if (startsWith(p.pos, "stream")) {
                int q = p.pos + 6;
                if (q < buf.limit() && (buf.get(q) & 0xFF) == 13) {
                    q++;
                    if (q < buf.limit() && (buf.get(q) & 0xFF) == 10) q++;
                } else if (q < buf.limit() && (buf.get(q) & 0xFF) == 10) {
                    q++;
                }
                PdfDict d = (PdfDict) v;
                long len = -1;
                Object lo = d.get("Length");
                if (lo instanceof Long) {
                    len = (Long) lo;
                } else if (lo instanceof PdfRef && resolveLength) {
                    Object r = resolve(lo);
                    if (r instanceof Long) len = (Long) r;
                }
                int dataLen = -1;
                if (len >= 0 && q + len <= buf.limit()) {
                    int e = (int) (q + len);
                    int t = e;
                    while (t < buf.limit() && PdfParser.isWs(buf.get(t) & 0xFF)) t++;
                    if (startsWith(t, "endstream") || startsWith(t, "endobj")) dataLen = (int) len;
                }
                if (dataLen < 0) dataLen = scanForEndstream(q);
                PdfStream s = new PdfStream(d, q, dataLen);
                s.objNum = num;
                s.objGen = gen;
                v = s;
            }
        }
        return new Object[]{num, gen, v};
    }

    private int scanForEndstream(int from) {
        int n = buf.limit();
        for (int i = from; i + 9 <= n; i++) {
            if (buf.get(i) == 'e' && startsWith(i, "endstream")) {
                int e = i;
                if (e > from && (buf.get(e - 1) & 0xFF) == 10) e--;
                if (e > from && (buf.get(e - 1) & 0xFF) == 13) e--;
                return e - from;
            }
        }
        return n - from;
    }

    private Object getObject(int num) {
        Object c = cache.get(num);
        if (c != null) return c == PdfParser.NULL ? null : c;
        Entry e = xref.get(num);
        if (e == null || e.type == 0) return null;
        Object v = null;
        try {
            if (e.type == 1) {
                Object[] r = readIndirectAt((int) (e.a + headerOffset), true);
                if (r == null || (Integer) r[0] != num) {
                    if (!rebuilt) {
                        try {
                            rebuild();
                        } catch (IOException ex) {
                            return null;
                        }
                        return getObject(num);
                    }
                    return null;
                }
                v = r[2];
                if (security != null && num != encryptObjNum) v = decryptValue(v, num, (Integer) r[1]);
            } else {
                v = loadFromObjStm(num, e);
            }
        } catch (RuntimeException ex) {
            return null;
        }
        if (cache.size() > 4000) cache.clear();
        cache.put(num, v == null ? PdfParser.NULL : v);
        return v;
    }

    private Object decryptValue(Object v, int num, int gen) {
        if (v instanceof PdfString) return new PdfString(security.decryptString(((PdfString) v).bytes, num, gen));
        if (v instanceof List) {
            @SuppressWarnings("unchecked") List<Object> l = (List<Object>) v;
            for (int i = 0; i < l.size(); i++) l.set(i, decryptValue(l.get(i), num, gen));
            return l;
        }
        if (v instanceof PdfDict) {
            PdfDict d = (PdfDict) v;
            for (Map.Entry<String, Object> e : d.entrySet()) e.setValue(decryptValue(e.getValue(), num, gen));
            return d;
        }
        if (v instanceof PdfStream) {
            decryptValue(((PdfStream) v).dict, num, gen);
            return v;
        }
        return v;
    }

    private Object loadFromObjStm(int num, Entry e) {
        int sn = (int) e.a;
        Map<Integer, Object> m = objStmCache.get(sn);
        if (m == null) {
            m = new HashMap<Integer, Object>();
            Object so = getObject(sn);
            if (so instanceof PdfStream) {
                try {
                    PdfStream s = (PdfStream) so;
                    byte[] data = decodedBytes(s);
                    int n = intValue(s.dict.get("N"), 0);
                    int first = intValue(s.dict.get("First"), 0);
                    PdfParser hp = PdfParser.of(data);
                    int[] nums = new int[n], offs = new int[n];
                    int cnt = 0;
                    for (int i = 0; i < n; i++) {
                        Object a = hp.nextToken(), b = hp.nextToken();
                        if (!(a instanceof Long) || !(b instanceof Long)) break;
                        nums[i] = (int) ((Long) a).longValue();
                        offs[i] = (int) ((Long) b).longValue();
                        cnt++;
                    }
                    ByteBuffer bb = ByteBuffer.wrap(data);
                    for (int i = 0; i < cnt; i++) {
                        int at = first + offs[i];
                        if (at < 0 || at >= data.length) continue;
                        Object v = new PdfParser(bb, at).nextObject();
                        if (v instanceof PdfParser.Op || v == PdfParser.EOF || v == PdfParser.NULL) v = null;
                        if (v != null) m.put(nums[i], v);
                    }
                } catch (PdfException ex) {
                    // a damaged object stream gives no objects
                }
            }
            if (objStmCache.size() > 16) objStmCache.clear();
            objStmCache.put(sn, m);
        }
        return m.get(num);
    }

    // ------------------------------------------------------------------ rebuilding a damaged file

    /** Finds the objects by reading through the whole file. Used when the cross reference table is missing or wrong. */
    private void rebuild() throws IOException {
        rebuilt = true;
        xref.clear();
        cache.clear();
        objStmCache.clear();
        pages = null;
        int n = buf.limit();
        List<PdfDict> trailers = new ArrayList<PdfDict>();
        List<Integer> streamsToCheck = new ArrayList<Integer>();
        for (int i = headerOffset; i < n; i++) {
            int c = buf.get(i) & 0xFF;
            if (c == 'o' && i + 2 < n && buf.get(i + 1) == 'b' && buf.get(i + 2) == 'j' && i > 0
                    && PdfParser.isWs(buf.get(i - 1) & 0xFF)
                    && (i + 3 >= n || PdfParser.isWs(buf.get(i + 3) & 0xFF) || PdfParser.isDelim(buf.get(i + 3) & 0xFF))) {
                int p = i - 1;
                while (p >= 0 && PdfParser.isWs(buf.get(p) & 0xFF)) p--;
                int genEnd = p + 1;
                while (p >= 0 && buf.get(p) >= '0' && buf.get(p) <= '9') p--;
                int genStart = p + 1;
                if (genStart < genEnd && p >= 0 && PdfParser.isWs(buf.get(p) & 0xFF)) {
                    while (p >= 0 && PdfParser.isWs(buf.get(p) & 0xFF)) p--;
                    int numEnd = p + 1;
                    while (p >= 0 && buf.get(p) >= '0' && buf.get(p) <= '9') p--;
                    int numStart = p + 1;
                    if (numStart < numEnd && numEnd - numStart < 10 && genEnd - genStart < 6) {
                        int num = Integer.parseInt(ascii(numStart, numEnd));
                        int gen = Integer.parseInt(ascii(genStart, genEnd));
                        xref.put(num, new Entry(1, numStart - headerOffset, gen));
                        streamsToCheck.add(num);
                    }
                }
                i += 2;
            } else if (c == 't' && startsWith(i, "trailer")) {
                Object o = new PdfParser(buf, i + 7).nextObject();
                if (o instanceof PdfDict) trailers.add((PdfDict) o);
                i += 6;
            }
        }
        // trailer: the last one that has a Root; or the dictionary of a cross reference stream
        PdfDict tr = null;
        for (PdfDict t : trailers) if (t.get("Root") != null) tr = t;
        List<Integer> objStms = new ArrayList<Integer>();
        for (int num : streamsToCheck) {
            Entry e = xref.get(num);
            if (e == null || e.type != 1) continue;
            Object[] r = readIndirectAt((int) (e.a + headerOffset), false);
            if (r == null || !(r[2] instanceof PdfStream)) continue;
            PdfDict d = ((PdfStream) r[2]).dict;
            Object type = d.get("Type");
            if (type instanceof PdfName && ((PdfName) type).value.equals("XRef") && d.get("Root") != null) tr = d;
            if (type instanceof PdfName && ((PdfName) type).value.equals("ObjStm")) objStms.add(num);
        }
        if (tr == null) {
            tr = new PdfDict();
            for (int num : streamsToCheck) {
                Entry e = xref.get(num);
                Object[] r = e == null ? null : readIndirectAt((int) (e.a + headerOffset), false);
                if (r != null && r[2] instanceof PdfDict) {
                    Object type = ((PdfDict) r[2]).get("Type");
                    if (type instanceof PdfName && ((PdfName) type).value.equals("Catalog")) tr.put("Root", new PdfRef(num, 0));
                }
            }
        }
        trailer = tr;
        if (security == null) setupSecurity();
        // objects that are inside object streams
        for (int sn : objStms) {
            Object so = getObject(sn);
            if (!(so instanceof PdfStream)) continue;
            try {
                PdfStream s = (PdfStream) so;
                byte[] data = decodedBytes(s);
                int cnt = intValue(s.dict.get("N"), 0);
                PdfParser hp = PdfParser.of(data);
                for (int i = 0; i < cnt; i++) {
                    Object a = hp.nextToken(), b = hp.nextToken();
                    if (!(a instanceof Long) || !(b instanceof Long)) break;
                    int on = (int) ((Long) a).longValue();
                    if (!xref.containsKey(on)) xref.put(on, new Entry(2, sn, i));
                }
            } catch (PdfException ex) {
                // not usable
            }
        }
        if (trailer.get("Root") == null) throw new PdfException("This file is not a readable PDF");
    }

    private String ascii(int from, int to) {
        char[] ch = new char[to - from];
        for (int i = from; i < to; i++) ch[i - from] = (char) (buf.get(i) & 0xFF);
        return new String(ch);
    }

    // ------------------------------------------------------------------ password and decryption

    private void setupSecurity() throws PdfException {
        Object encObj = trailer == null ? null : trailer.get("Encrypt");
        if (encObj == null || encObj == PdfParser.NULL) {
            security = null;
            return;
        }
        if (encObj instanceof PdfRef) encryptObjNum = ((PdfRef) encObj).num;
        PdfDict enc = asDict(encObj);
        if (enc == null) throw new PdfException("The security data of this PDF is damaged");
        byte[] id0 = new byte[0];
        Object idArr = resolve(trailer.get("ID"));
        if (idArr instanceof List && !((List<?>) idArr).isEmpty()) {
            Object f = resolve(((List<?>) idArr).get(0));
            if (f instanceof PdfString) id0 = ((PdfString) f).bytes;
        }
        PdfSecurity s = PdfSecurity.open(enc, id0, password, this);
        security = s;
        Object keep = cache.get(encryptObjNum);
        cache.clear();
        objStmCache.clear();
        if (keep != null && encryptObjNum >= 0) cache.put(encryptObjNum, keep);
        pages = null;
    }

    public boolean isEncrypted() {
        return security != null;
    }

    // ------------------------------------------------------------------ stream data

    private boolean shouldDecrypt(PdfStream s) {
        Object type = s.dict.get("Type");
        if (type instanceof PdfName) {
            String t = ((PdfName) type).value;
            if (t.equals("XRef")) return false;
            if (t.equals("Metadata") && !security.encryptMetadata()) return false;
        }
        Object f = s.dict.get("Filter");
        PdfName first = null;
        if (f instanceof PdfName) first = (PdfName) f;
        else if (f instanceof List && !((List<?>) f).isEmpty() && ((List<?>) f).get(0) instanceof PdfName) first = (PdfName) ((List<?>) f).get(0);
        if (first != null && first.value.equals("Crypt")) {
            Object dp = s.dict.get("DecodeParms");
            if (dp instanceof List && !((List<?>) dp).isEmpty()) dp = ((List<?>) dp).get(0);
            PdfDict d = asDict(dp);
            String name = d == null ? "Identity" : nameValue(d.get("Name"), "Identity");
            if (name.equals("Identity")) return false;
        }
        return true;
    }

    /** The bytes of a stream as they are in the file, but decrypted (still compressed). */
    byte[] rawBytes(PdfStream s, boolean decrypt) {
        byte[] data;
        if (s.inline != null) {
            data = s.inline;
        } else {
            data = new byte[s.length];
            ByteBuffer d = buf.duplicate();
            d.position(s.start);
            d.get(data, 0, s.length);
        }
        if (decrypt && security != null && s.inline == null && s.objNum >= 0 && shouldDecrypt(s)) {
            data = security.decryptStream(data, s.objNum, s.objGen);
        }
        return data;
    }

    /** Decrypted but not decompressed (used to write an unprotected copy). */
    byte[] decryptedRawBytes(PdfStream s) {
        return rawBytes(s, true);
    }

    /** The data of a stream, decrypted and decompressed. Pictures (JPEG ...) throw PdfException. */
    public byte[] decodedBytes(PdfStream s) throws PdfException {
        return PdfFilters.decode(rawBytes(s, true), this, s.dict, false);
    }

    // ------------------------------------------------------------------ helpers for values

    /** Follows references. Returns null for null. */
    public Object resolve(Object o) {
        int guard = 0;
        while (o instanceof PdfRef && guard++ < 40) o = getObject(((PdfRef) o).num);
        if (o == PdfParser.NULL) return null;
        return o;
    }

    int intValue(Object o, int def) {
        Object r = resolve(o);
        return r instanceof Number ? ((Number) r).intValue() : def;
    }

    long longValue(Object o, long def) {
        Object r = resolve(o);
        return r instanceof Number ? ((Number) r).longValue() : def;
    }

    double doubleValue(Object o, double def) {
        Object r = resolve(o);
        return r instanceof Number ? ((Number) r).doubleValue() : def;
    }

    String nameValue(Object o, String def) {
        Object r = resolve(o);
        return r instanceof PdfName ? ((PdfName) r).value : def;
    }

    /** A dictionary (or the dictionary of a stream), or null. */
    PdfDict asDict(Object o) {
        Object r = resolve(o);
        if (r instanceof PdfDict) return (PdfDict) r;
        if (r instanceof PdfStream) return ((PdfStream) r).dict;
        return null;
    }

    List<Object> asArray(Object o) {
        Object r = resolve(o);
        if (r instanceof List) {
            @SuppressWarnings("unchecked") List<Object> l = (List<Object>) r;
            return l;
        }
        return null;
    }

    PdfStream asStream(Object o) {
        Object r = resolve(o);
        return r instanceof PdfStream ? (PdfStream) r : null;
    }

    public PdfDict trailer() {
        return trailer;
    }

    /** Numbers of all objects that exist in the file (for writing a copy). */
    List<Integer> objectNumbers() {
        List<Integer> l = new ArrayList<Integer>();
        for (Map.Entry<Integer, Entry> e : xref.entrySet()) if (e.getValue().type != 0) l.add(e.getKey());
        Collections.sort(l);
        return l;
    }

    Object objectForCopy(int num) {
        Object o = getObject(num);
        cache.remove(num);
        return o;
    }

    int encryptObjectNumber() {
        return encryptObjNum;
    }

    // ------------------------------------------------------------------ pages

    public int pageCount() {
        return getPages().size();
    }

    /** The dictionary of page index (0 is the first page). */
    public PdfDict page(int index) {
        return getPages().get(index);
    }

    /** A value of the page, or of the page tree above it (Resources, MediaBox ...). */
    Object inherited(PdfDict page, String key) {
        PdfDict d = page;
        for (int i = 0; i < 64 && d != null; i++) {
            Object v = d.get(key);
            if (v != null && resolve(v) != null) return v;
            d = asDict(d.get("Parent"));
        }
        return null;
    }

    private List<PdfDict> getPages() {
        if (pages != null) return pages;
        List<PdfDict> list = new ArrayList<PdfDict>();
        PdfDict root = asDict(trailer.get("Root"));
        Set<Integer> seen = new HashSet<Integer>();
        if (root != null) collectPages(root.get("Pages"), list, seen, 0);
        if (list.isEmpty()) {
            // damaged page tree: every object that says it is a page, in the order of the numbers
            for (int num : objectNumbers()) {
                Object o = getObject(num);
                if (o instanceof PdfDict) {
                    Object t = ((PdfDict) o).get("Type");
                    if (t instanceof PdfName && ((PdfName) t).value.equals("Page")) list.add((PdfDict) o);
                }
            }
        }
        pages = list;
        return list;
    }

    private void collectPages(Object node, List<PdfDict> out, Set<Integer> seen, int depth) {
        if (depth > 64) return;
        if (node instanceof PdfRef && !seen.add(((PdfRef) node).num)) return;
        PdfDict d = asDict(node);
        if (d == null) return;
        List<Object> kids = asArray(d.get("Kids"));
        Object type = resolve(d.get("Type"));
        boolean isPages = kids != null && !(type instanceof PdfName && ((PdfName) type).value.equals("Page"));
        if (isPages) {
            for (Object k : kids) collectPages(k, out, seen, depth + 1);
        } else {
            out.add(d);
        }
    }
}
