package com.wajeeh.fmarchive;

import java.io.IOException;
import java.io.InputStream;

/**
 * Unpacks bzip2 data (.bz2, and the bzip2 part of .tar.bz2). Written from the public description of the bzip2 format.
 *
 * Understands every normal bzip2 file: block sizes 100k to 900k, several streams one after another (as made by
 * pbzip2), and checks the CRC of every block and of the whole stream, so damaged data gives an IOException.
 * Data after the last stream is ignored, like the bzip2 program does. The old "randomised" blocks (bzip2 0.9.0,
 * before 1999) are refused with a clear message.
 *
 * Only unpacking is offered, because the file manager only needs to open bzip2 files.
 */
public final class BZip2InputStream extends InputStream {

    private static final int MAX_CODE_LEN = 23;
    private static final int MAX_ALPHA = 258;
    private static final int MAX_GROUPS = 6;
    private static final int GROUP_SIZE = 50;
    private static final int MAX_SELECTORS = 18002;
    private static final int MAX_RUN = 2 * 1024 * 1024;

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 24;
            for (int k = 0; k < 8; k++) c = (c & 0x80000000) != 0 ? (c << 1) ^ 0x04C11DB7 : (c << 1);
            CRC_TABLE[i] = c;
        }
    }

    private final InputStream in;
    private final byte[] inBuf = new byte[1 << 16];
    private int inPos = 0;
    private int inEnd = 0;
    private long bitBuf = 0;
    private int bitCount = 0;
    private boolean closed = false;

    private int blockSize100k = 0;
    private int[] tt;
    private boolean eof = false;
    private boolean inBlock = false;

    // the block that is being given out
    private int tPos;
    private int nblock;
    private int used;
    private int runLen;
    private int lastByte;
    private int pendingByte;
    private int pendingCount;
    private int storedBlockCrc;
    private int calcCrc;
    private int combinedCrc;

    // tables of one block
    private final int[] seqToUnseq = new int[256];
    private final int[] yy = new int[256];
    private final int[] unzftab = new int[256];
    private final int[] cftab = new int[257];
    private final byte[] selector = new byte[MAX_SELECTORS];
    private final byte[][] lens = new byte[MAX_GROUPS][MAX_ALPHA];
    private final int[][] limit = new int[MAX_GROUPS][MAX_CODE_LEN + 1];
    private final int[][] base = new int[MAX_GROUPS][MAX_CODE_LEN + 2];
    private final int[][] perm = new int[MAX_GROUPS][MAX_ALPHA];
    private final int[] minLens = new int[MAX_GROUPS];

    public BZip2InputStream(InputStream in) throws IOException {
        if (in == null) throw new NullPointerException("in");
        this.in = in;
        if (!readStreamHeader(true)) throw new IOException("This is not a bzip2 file");
    }

    // ------------------------------------------------------------------ reading bits

    private int nextByte() throws IOException {
        if (inPos >= inEnd) {
            int n = in.read(inBuf, 0, inBuf.length);
            if (n <= 0) return -1;
            inPos = 0;
            inEnd = n;
        }
        return inBuf[inPos++] & 0xFF;
    }

    /** Reads n bits (1..32) from the stream, most significant bit first. */
    private int bits(int n) throws IOException {
        while (bitCount < n) {
            int b = nextByte();
            if (b < 0) throw new IOException("The bzip2 file is cut off");
            bitBuf = (bitBuf << 8) | b;
            bitCount += 8;
        }
        int v = (int) ((bitBuf >>> (bitCount - n)) & ((1L << n) - 1));
        bitCount -= n;
        return v;
    }

    private int bit() throws IOException {
        return bits(1);
    }

    // ------------------------------------------------------------------ streams and blocks

    /** Reads "BZh" and the block size. Returns false when there is no (more) bzip2 data. */
    private boolean readStreamHeader(boolean first) throws IOException {
        int b = nextBitsByte();
        if (b < 0) {
            if (first) throw new IOException("The bzip2 file is empty");
            return false;
        }
        if (b != 'B') {
            if (first) throw new IOException("This is not a bzip2 file");
            return false;   // data after the last stream is ignored
        }
        int z = nextBitsByte();
        int h = nextBitsByte();
        int level = nextBitsByte();
        if (z != 'Z' || h != 'h' || level < '1' || level > '9') {
            if (first) throw new IOException("This is not a bzip2 file");
            return false;
        }
        int size = level - '0';
        if (tt == null || size != blockSize100k) {
            blockSize100k = size;
            tt = new int[size * 100000];
        }
        combinedCrc = 0;
        return true;
    }

    /** The next whole byte (from the bit buffer first), or -1 at the end of the data. */
    private int nextBitsByte() throws IOException {
        if (bitCount >= 8) {
            bitCount -= 8;
            return (int) ((bitBuf >>> bitCount) & 0xFF);
        }
        bitCount = 0;   // the unused bits of a partial byte are dropped
        return nextByte();
    }

    private boolean startNextBlock() throws IOException {
        int hi = bits(24);
        int lo = bits(24);
        if (hi == 0x314159 && lo == 0x265359) {
            storedBlockCrc = (bits(16) << 16) | bits(16);
            readBlock();
            tPos = tt[origPtr] >>> 8;
            used = 0;
            runLen = 0;
            lastByte = -1;
            pendingCount = 0;
            calcCrc = -1;
            inBlock = true;
            return true;
        }
        if (hi == 0x177245 && lo == 0x385090) {
            int stored = (bits(16) << 16) | bits(16);
            if (stored != combinedCrc) throw new IOException("The bzip2 data is damaged (the whole-file check number is wrong)");
            bitCount -= bitCount & 7;   // the next stream starts on a whole byte
            if (!readStreamHeader(false)) eof = true;
            return false;
        }
        throw new IOException("The bzip2 data is damaged (a block header is not valid)");
    }

    private void finishBlock() throws IOException {
        int crc = ~calcCrc;
        if (crc != storedBlockCrc) throw new IOException("The bzip2 data is damaged (a block check number is wrong)");
        combinedCrc = ((combinedCrc << 1) | (combinedCrc >>> 31)) ^ crc;
        inBlock = false;
    }

    private int origPtr;

    /** Reads and decodes one block into tt (the data before the reverse Burrows-Wheeler step is done). */
    private void readBlock() throws IOException {
        if (bit() != 0) throw new IOException("This bzip2 file uses an old format (randomised blocks) that is not supported");
        origPtr = bits(24);

        // which byte values are used
        int inUse16 = bits(16);
        int nInUse = 0;
        for (int i = 0; i < 16; i++) {
            if ((inUse16 & (0x8000 >>> i)) != 0) {
                int m = bits(16);
                for (int j = 0; j < 16; j++) {
                    if ((m & (0x8000 >>> j)) != 0) seqToUnseq[nInUse++] = i * 16 + j;
                }
            }
        }
        if (nInUse == 0) throw new IOException("The bzip2 data is damaged (no byte values)");
        int alphaSize = nInUse + 2;

        // which Huffman table is used for which group of 50 symbols
        int nGroups = bits(3);
        if (nGroups < 2 || nGroups > MAX_GROUPS) throw new IOException("The bzip2 data is damaged (table count)");
        int nSelectors = bits(15);
        if (nSelectors < 1) throw new IOException("The bzip2 data is damaged (selector count)");
        byte[] pos = new byte[MAX_GROUPS];
        for (int i = 0; i < nGroups; i++) pos[i] = (byte) i;
        for (int i = 0; i < nSelectors; i++) {
            int j = 0;
            while (bit() == 1) {
                j++;
                if (j >= nGroups) throw new IOException("The bzip2 data is damaged (selector)");
            }
            if (i < MAX_SELECTORS) {
                byte tmp = pos[j];
                for (int k = j; k > 0; k--) pos[k] = pos[k - 1];
                pos[0] = tmp;
                selector[i] = tmp;
            }
        }
        if (nSelectors > MAX_SELECTORS) nSelectors = MAX_SELECTORS;

        // the code lengths of the Huffman tables
        for (int t = 0; t < nGroups; t++) {
            int curr = bits(5);
            for (int i = 0; i < alphaSize; i++) {
                while (true) {
                    if (curr < 1 || curr > 20) throw new IOException("The bzip2 data is damaged (code length)");
                    if (bit() == 0) break;
                    if (bit() == 0) curr++;
                    else curr--;
                }
                lens[t][i] = (byte) curr;
            }
        }
        for (int t = 0; t < nGroups; t++) makeDecodeTables(t, alphaSize);

        // the symbols
        for (int i = 0; i < 256; i++) {
            yy[i] = i;
            unzftab[i] = 0;
        }
        int eob = nInUse + 1;
        int nblockMax = 100000 * blockSize100k;
        int groupNo = -1;
        int groupPos = 0;
        int nb = 0;
        int[] lim = null;
        int[] bas = null;
        int[] prm = null;
        int minLen = 0;

        int sym = -1;
        boolean haveSym = false;
        while (true) {
            if (!haveSym) {
                if (groupPos == 0) {
                    groupNo++;
                    if (groupNo >= nSelectors) throw new IOException("The bzip2 data is damaged (ran out of selectors)");
                    groupPos = GROUP_SIZE;
                    int g = selector[groupNo];
                    lim = limit[g];
                    bas = base[g];
                    prm = perm[g];
                    minLen = minLens[g];
                }
                groupPos--;
                int zn = minLen;
                int zvec = bits(zn);
                while (true) {
                    if (zn > 20) throw new IOException("The bzip2 data is damaged (code)");
                    if (zvec <= lim[zn]) break;
                    zn++;
                    zvec = (zvec << 1) | bit();
                }
                int idx = zvec - bas[zn];
                if (idx < 0 || idx >= MAX_ALPHA) throw new IOException("The bzip2 data is damaged (symbol)");
                sym = prm[idx];
            }
            haveSym = false;
            if (sym == eob) break;

            if (sym == 0 || sym == 1) {
                // a run of the same byte, written in a special number system
                int es = -1;
                int n = 1;
                do {
                    if (n >= MAX_RUN) throw new IOException("The bzip2 data is damaged (run too long)");
                    es += (sym == 0 ? 1 : 2) * n;
                    n <<= 1;
                    // next symbol
                    if (groupPos == 0) {
                        groupNo++;
                        if (groupNo >= nSelectors) throw new IOException("The bzip2 data is damaged (ran out of selectors)");
                        groupPos = GROUP_SIZE;
                        int g = selector[groupNo];
                        lim = limit[g];
                        bas = base[g];
                        prm = perm[g];
                        minLen = minLens[g];
                    }
                    groupPos--;
                    int zn = minLen;
                    int zvec = bits(zn);
                    while (true) {
                        if (zn > 20) throw new IOException("The bzip2 data is damaged (code)");
                        if (zvec <= lim[zn]) break;
                        zn++;
                        zvec = (zvec << 1) | bit();
                    }
                    int idx = zvec - bas[zn];
                    if (idx < 0 || idx >= MAX_ALPHA) throw new IOException("The bzip2 data is damaged (symbol)");
                    sym = prm[idx];
                } while (sym == 0 || sym == 1);
                es++;
                int uc = seqToUnseq[yy[0]];
                unzftab[uc] += es;
                if (nb + es > nblockMax) throw new IOException("The bzip2 data is damaged (block too big)");
                while (es > 0) {
                    tt[nb++] = uc;
                    es--;
                }
                haveSym = true;   // the symbol that ended the run is handled in the next turn
            } else {
                if (nb >= nblockMax) throw new IOException("The bzip2 data is damaged (block too big)");
                int nn = sym - 1;
                if (nn >= nInUse) throw new IOException("The bzip2 data is damaged (move to front)");
                int tmp = yy[nn];
                for (int k = nn; k > 0; k--) yy[k] = yy[k - 1];
                yy[0] = tmp;
                int uc = seqToUnseq[tmp];
                unzftab[uc]++;
                tt[nb++] = uc;
            }
        }
        nblock = nb;
        if (origPtr < 0 || origPtr >= nblock) throw new IOException("The bzip2 data is damaged (start position)");

        // reverse Burrows-Wheeler: link every position to the next one
        cftab[0] = 0;
        for (int i = 0; i < 256; i++) cftab[i + 1] = cftab[i] + unzftab[i];
        if (cftab[256] != nblock) throw new IOException("The bzip2 data is damaged (byte counts)");
        for (int i = 0; i < nblock; i++) {
            int uc = tt[i] & 0xFF;
            tt[cftab[uc]] |= i << 8;
            cftab[uc]++;
        }
    }

    /** Builds the tables that turn a Huffman code back into a symbol. */
    private void makeDecodeTables(int t, int alphaSize) throws IOException {
        byte[] length = lens[t];
        int[] lim = limit[t];
        int[] bas = base[t];
        int[] prm = perm[t];
        int minLen = 32;
        int maxLen = 0;
        for (int i = 0; i < alphaSize; i++) {
            if (length[i] > maxLen) maxLen = length[i];
            if (length[i] < minLen) minLen = length[i];
        }
        minLens[t] = minLen;
        int pp = 0;
        for (int i = minLen; i <= maxLen; i++) {
            for (int j = 0; j < alphaSize; j++) {
                if (length[j] == i) prm[pp++] = j;
            }
        }
        for (int i = 0; i < MAX_CODE_LEN + 2; i++) bas[i] = 0;
        for (int i = 0; i < alphaSize; i++) bas[length[i] + 1]++;
        for (int i = 1; i < MAX_CODE_LEN + 2; i++) bas[i] += bas[i - 1];
        for (int i = 0; i < MAX_CODE_LEN + 1; i++) lim[i] = 0;
        int vec = 0;
        for (int i = minLen; i <= maxLen; i++) {
            vec += bas[i + 1] - bas[i];
            lim[i] = vec - 1;
            vec <<= 1;
        }
        for (int i = minLen + 1; i <= maxLen; i++) bas[i] = ((lim[i - 1] + 1) << 1) - bas[i];
    }

    // ------------------------------------------------------------------ giving out the data

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n < 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (closed) throw new IOException("The stream is closed");
        if (b == null) throw new NullPointerException("b");
        if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
        if (len == 0) return 0;
        int n = 0;
        int crc = calcCrc;
        while (n < len) {
            if (pendingCount > 0) {
                // the repeats that follow four equal bytes
                int take = Math.min(pendingCount, len - n);
                byte v = (byte) pendingByte;
                for (int i = 0; i < take; i++) {
                    b[off + n + i] = v;
                    crc = (crc << 8) ^ CRC_TABLE[(crc >>> 24) ^ (pendingByte & 0xFF)];
                }
                n += take;
                pendingCount -= take;
                continue;
            }
            if (!inBlock) {
                if (eof) break;
                calcCrc = crc;
                startNextBlock();
                crc = calcCrc;
                continue;
            }
            if (used >= nblock) {
                calcCrc = crc;
                finishBlock();
                continue;
            }
            tPos = tt[tPos];
            int c = tPos & 0xFF;
            tPos >>>= 8;
            used++;
            if (runLen == 4) {
                pendingByte = lastByte;
                pendingCount = c;
                runLen = 0;
                lastByte = -1;
                continue;
            }
            b[off + n++] = (byte) c;
            crc = (crc << 8) ^ CRC_TABLE[(crc >>> 24) ^ c];
            if (c == lastByte) {
                runLen++;
            } else {
                lastByte = c;
                runLen = 1;
            }
        }
        calcCrc = crc;
        return n == 0 ? -1 : n;
    }

    @Override
    public int available() {
        return 0;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            tt = null;
            in.close();
        }
    }
}
