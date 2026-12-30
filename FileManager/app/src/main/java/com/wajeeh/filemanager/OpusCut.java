package com.wajeeh.filemanager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

final class OpusCut {
    private final OutputStream out;
    private final int serial = new Random().nextInt();
    private final ByteArrayOutputStream body = new ByteArrayOutputStream(), lacing = new ByteArrayOutputStream();
    private final int skip;
    private int page = 0, pageSamples = 0;
    private long samples = 0;

    OpusCut(OutputStream out, byte[] head, int skip) throws IOException {
        this.out = out;
        this.skip = Math.max(0, Math.min(65535, skip));
        byte[] h = head(head);
        h[10] = (byte) this.skip;
        h[11] = (byte) (this.skip >> 8);
        put(h, h.length);
        write(0, 2);
        byte[] vendor = "FileManager".getBytes("US-ASCII");
        byte[] tags = ByteBuffer.allocate(16 + vendor.length).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusTags".getBytes("US-ASCII")).putInt(vendor.length).put(vendor).putInt(0).array();
        put(tags, tags.length);
        write(0, 0);
    }

    static byte[] head(byte[] data) throws IOException {
        byte[] name = {'O', 'p', 'u', 's', 'H', 'e', 'a', 'd'};
        for (int at = 0; at + 19 <= data.length; at++) {
            int k = 0;
            while (k < name.length && data[at + k] == name[k]) k++;
            if (k < name.length) continue;
            int size = data[at + 18] == 0 ? 19 : 21 + (data[at + 9] & 255);
            if (at + size > data.length) break;
            byte[] h = new byte[size];
            System.arraycopy(data, at, h, 0, size);
            return h;
        }
        throw new IOException("This Opus sound has no header");
    }

    static int preSkip(byte[] head) {
        return (head[10] & 255) | ((head[11] & 255) << 8);
    }

    static int samplesIn(byte[] p, int length) {
        if (length < 1) return 0;
        int config = (p[0] & 255) >> 3, code = p[0] & 3;
        int frame = config < 12 ? new int[]{480, 960, 1920, 2880}[config & 3]
                : config < 16 ? new int[]{480, 960}[config & 1] : new int[]{120, 240, 480, 960}[config & 3];
        int frames = code == 0 ? 1 : code < 3 ? 2 : length > 1 ? p[1] & 63 : 0;
        return frame * frames;
    }

    long samples() {
        return samples;
    }

    void add(byte[] packet, int length) throws IOException {
        int n = samplesIn(packet, length);
        if (pageSamples > 0 && (pageSamples + n > 48000 || lacing.size() + length / 255 + 1 > 255)) {
            write(samples, 0);
        }
        put(packet, length);
        pageSamples += n;
        samples += n;
    }

    void finish(long length) throws IOException {
        if (samples <= skip) throw new IOException("There is no sound in the chosen part");
        write(Math.min(samples, skip + Math.max(1, length)), 4);
    }

    private void put(byte[] data, int length) throws IOException {
        if (length / 255 + 1 > 255) throw new IOException("A block of this sound is too large");
        for (int left = length; ; left -= 255) {
            lacing.write(Math.min(255, left));
            if (left < 255) break;
        }
        body.write(data, 0, length);
    }

    private void write(long granule, int type) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(27 + lacing.size() + body.size()).order(ByteOrder.LITTLE_ENDIAN);
        b.put("OggS".getBytes("US-ASCII")).put((byte) 0).put((byte) type).putLong(granule).putInt(serial)
                .putInt(page++).putInt(0).put((byte) lacing.size()).put(lacing.toByteArray()).put(body.toByteArray());
        byte[] all = b.array();
        int crc = 0;
        for (byte x : all) {
            crc ^= (x & 255) << 24;
            for (int i = 0; i < 8; i++) crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04c11db7 : crc << 1;
        }
        b.putInt(22, crc);
        out.write(all);
        lacing.reset();
        body.reset();
        pageSamples = 0;
    }
}
