package com.wajeeh.fmpdf;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads PDF objects and content stream operators from bytes. Numbers are Long or Double, true / false are Boolean,
 * strings PdfString, names PdfName, arrays List, dictionaries PdfDict, "null" is PdfParser.NULL.
 */
final class PdfParser {

    static final Object EOF = new Object() {
        @Override public String toString() {
            return "EOF";
        }
    };
    static final Object NULL = new Object() {
        @Override public String toString() {
            return "null";
        }
    };
    private static final Object CLOSE_ARRAY = new Object();
    private static final Object CLOSE_DICT = new Object();

    /** A word that is not an object: obj, endobj, stream, R, and all the operators of page content (Tj, BT ...). */
    static final class Op {
        final String name;

        Op(String name) {
            this.name = name;
        }

        @Override public String toString() {
            return name;
        }
    }

    final ByteBuffer b;
    final int limit;
    int pos;

    PdfParser(ByteBuffer b, int pos) {
        this.b = b;
        this.limit = b.limit();
        this.pos = pos;
    }

    static PdfParser of(byte[] data) {
        return new PdfParser(ByteBuffer.wrap(data), 0);
    }

    static boolean isWs(int c) {
        return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32;
    }

    static boolean isDelim(int c) {
        return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%';
    }

    int peekByte() {
        return pos < limit ? b.get(pos) & 0xFF : -1;
    }

    void skipWs() {
        while (pos < limit) {
            int c = b.get(pos) & 0xFF;
            if (isWs(c)) {
                pos++;
            } else if (c == '%') {
                while (pos < limit) {
                    int d = b.get(pos) & 0xFF;
                    if (d == 10 || d == 13) break;
                    pos++;
                }
            } else {
                break;
            }
        }
    }

    /** Next object or operator of a content stream (references are not used there). */
    Object nextToken() {
        return parse(false);
    }

    /** Next object of a file (a number followed by "gen R" becomes a PdfRef). Words give an Op. */
    Object nextObject() {
        return parse(true);
    }

    private Object parse(boolean refs) {
        skipWs();
        if (pos >= limit) return EOF;
        int c = b.get(pos) & 0xFF;
        switch (c) {
            case '/':
                pos++;
                return new PdfName(readName());
            case '(':
                pos++;
                return readLiteralString();
            case '[': {
                pos++;
                List<Object> list = new ArrayList<Object>();
                while (true) {
                    Object o = parse(refs);
                    if (o == EOF || o == CLOSE_ARRAY) break;
                    if (o == CLOSE_DICT) continue;
                    if (o instanceof Op) {
                        String n = ((Op) o).name;
                        if (n.equals("endobj") || n.equals("endstream")) break;
                        continue;
                    }
                    list.add(o);
                }
                return list;
            }
            case ']':
                pos++;
                return CLOSE_ARRAY;
            case '<':
                if (pos + 1 < limit && (b.get(pos + 1) & 0xFF) == '<') {
                    pos += 2;
                    return readDict(refs);
                }
                pos++;
                return readHexString();
            case '>':
                if (pos + 1 < limit && (b.get(pos + 1) & 0xFF) == '>') {
                    pos += 2;
                    return CLOSE_DICT;
                }
                pos++;
                return parse(refs);
            case ')':
                pos++;
                return parse(refs);
            case '{':
            case '}':
                pos++;
                return new Op(String.valueOf((char) c));
            default:
                break;
        }
        int start = pos;
        while (pos < limit) {
            int d = b.get(pos) & 0xFF;
            if (isWs(d) || isDelim(d)) break;
            pos++;
        }
        if (pos == start) {
            pos++;
            return parse(refs);
        }
        String tok = ascii(start, pos);
        char f = tok.charAt(0);
        if ((f >= '0' && f <= '9') || f == '+' || f == '-' || f == '.') {
            Number n = parseNumber(tok);
            if (n != null) {
                if (refs && n instanceof Long && n.longValue() >= 0 && tok.indexOf('.') < 0) {
                    int save = pos;
                    skipWs();
                    int s2 = pos;
                    while (pos < limit && (b.get(pos) & 0xFF) >= '0' && (b.get(pos) & 0xFF) <= '9') pos++;
                    if (pos > s2 && pos - s2 < 8) {
                        String g = ascii(s2, pos);
                        skipWs();
                        if (pos < limit && (b.get(pos) & 0xFF) == 'R'
                                && (pos + 1 >= limit || isWs(b.get(pos + 1) & 0xFF) || isDelim(b.get(pos + 1) & 0xFF))) {
                            pos++;
                            return new PdfRef((int) n.longValue(), Integer.parseInt(g));
                        }
                    }
                    pos = save;
                }
                return n;
            }
        }
        if (tok.equals("true")) return Boolean.TRUE;
        if (tok.equals("false")) return Boolean.FALSE;
        if (tok.equals("null")) return NULL;
        return new Op(tok);
    }

    private String ascii(int from, int to) {
        char[] ch = new char[to - from];
        for (int i = from; i < to; i++) ch[i - from] = (char) (b.get(i) & 0xFF);
        return new String(ch);
    }

    /** "12", "-3", "+4", "3.14", ".5", "5.", "--5" (some writers do this). Null when it is not a number. */
    static Number parseNumber(String t) {
        int i = 0, n = t.length();
        boolean neg = false;
        while (i < n && (t.charAt(i) == '+' || t.charAt(i) == '-')) {
            if (t.charAt(i) == '-') neg = true;
            i++;
        }
        if (i >= n) return Long.valueOf(0);
        long ip = 0;
        boolean digits = false;
        boolean real = false;
        double frac = 0, scale = 0.1;
        for (; i < n; i++) {
            char c = t.charAt(i);
            if (c >= '0' && c <= '9') {
                digits = true;
                if (!real) {
                    if (ip < (Long.MAX_VALUE - 9) / 10) ip = ip * 10 + (c - '0');
                } else {
                    frac += (c - '0') * scale;
                    scale /= 10;
                }
            } else if (c == '.' && !real) {
                real = true;
            } else if (c == '-' && i > 0) {
                continue;   // "12-3" style damage: ignore the rest of the sign
            } else {
                return null;
            }
        }
        if (!digits && !real) return null;
        if (real) {
            double v = ip + frac;
            return Double.valueOf(neg ? -v : v);
        }
        return Long.valueOf(neg ? -ip : ip);
    }

    private String readName() {
        StringBuilder sb = new StringBuilder();
        while (pos < limit) {
            int c = b.get(pos) & 0xFF;
            if (isWs(c) || isDelim(c)) break;
            pos++;
            if (c == '#' && pos + 1 < limit) {
                int h1 = hex(b.get(pos) & 0xFF), h2 = hex(b.get(pos + 1) & 0xFF);
                if (h1 >= 0 && h2 >= 0) {
                    sb.append((char) (h1 * 16 + h2));
                    pos += 2;
                    continue;
                }
            }
            sb.append((char) c);
        }
        return sb.toString();
    }

    static int hex(int c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private PdfString readLiteralString() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int depth = 1;
        while (pos < limit) {
            int c = b.get(pos++) & 0xFF;
            if (c == '\\') {
                if (pos >= limit) break;
                int d = b.get(pos++) & 0xFF;
                switch (d) {
                    case 'n': out.write(10); break;
                    case 'r': out.write(13); break;
                    case 't': out.write(9); break;
                    case 'b': out.write(8); break;
                    case 'f': out.write(12); break;
                    case '(': out.write('('); break;
                    case ')': out.write(')'); break;
                    case '\\': out.write('\\'); break;
                    case 13:
                        if (pos < limit && (b.get(pos) & 0xFF) == 10) pos++;
                        break;
                    case 10:
                        break;
                    default:
                        if (d >= '0' && d <= '7') {
                            int v = d - '0';
                            for (int k = 0; k < 2 && pos < limit; k++) {
                                int e = b.get(pos) & 0xFF;
                                if (e < '0' || e > '7') break;
                                v = v * 8 + (e - '0');
                                pos++;
                            }
                            out.write(v & 0xFF);
                        } else {
                            out.write(d);
                        }
                        break;
                }
            } else if (c == '(') {
                depth++;
                out.write(c);
            } else if (c == ')') {
                depth--;
                if (depth == 0) break;
                out.write(c);
            } else if (c == 13) {   // a line end inside a string is one \n
                if (pos < limit && (b.get(pos) & 0xFF) == 10) pos++;
                out.write(10);
            } else {
                out.write(c);
            }
        }
        return new PdfString(out.toByteArray());
    }

    private PdfString readHexString() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int hi = -1;
        while (pos < limit) {
            int c = b.get(pos++) & 0xFF;
            if (c == '>') break;
            int h = hex(c);
            if (h < 0) continue;
            if (hi < 0) {
                hi = h;
            } else {
                out.write(hi * 16 + h);
                hi = -1;
            }
        }
        if (hi >= 0) out.write(hi * 16);
        return new PdfString(out.toByteArray());
    }

    private PdfDict readDict(boolean refs) {
        PdfDict d = new PdfDict();
        while (true) {
            Object k = parse(refs);
            if (k == EOF || k == CLOSE_DICT) break;
            if (k instanceof Op) {
                String n = ((Op) k).name;
                if (n.equals("endobj") || n.equals("stream") || n.equals("endstream")) {
                    pos -= n.length();
                    break;
                }
                continue;
            }
            if (!(k instanceof PdfName)) continue;
            Object v = parse(refs);
            if (v == EOF) break;
            if (v == CLOSE_DICT) {
                d.put(((PdfName) k).value, NULL);
                break;
            }
            if (v instanceof Op) {
                String n = ((Op) v).name;
                if (n.equals("endobj") || n.equals("stream") || n.equals("endstream")) {
                    pos -= n.length();
                    break;
                }
                continue;
            }
            if (v == CLOSE_ARRAY) continue;
            d.put(((PdfName) k).value, v);
        }
        return d;
    }
}
