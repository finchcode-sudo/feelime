package com.feelime.hwrspike;

import java.io.ByteArrayOutputStream;

/**
 * 在不依赖 protobuf 库的前提下，从 recospec 里删掉一个嵌套字段。
 * 用来把写字用的 recospec 改成「没有内嵌 LM FST」的版本，临时顶替手势 recospec（我们没有手势包）。
 */
final class ProtoStrip {
    private ProtoStrip() {}

    /** path 逐级给字段号，最后一级是要删除的字段。 */
    static byte[] drop(byte[] msg, long[] path) {
        return rewrite(msg, path, 0);
    }

    private static byte[] rewrite(byte[] b, long[] path, int d) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(b.length);
        int i = 0;
        while (i < b.length) {
            int start = i;
            long[] r = varint(b, i);
            long key = r[0];
            i = (int) r[1];
            long f = key >>> 3;
            int w = (int) (key & 7);
            int valStart = i;
            if (w == 0) {
                i = (int) varint(b, i)[1];
            } else if (w == 2) {
                long[] lr = varint(b, i);
                int len = (int) lr[0];
                valStart = (int) lr[1];
                i = valStart + len;
            } else if (w == 5) {
                i += 4;
            } else if (w == 1) {
                i += 8;
            } else {
                throw new IllegalArgumentException("wire " + w);
            }
            if (w == 2 && f == path[d]) {
                if (d == path.length - 1) continue; // 删除这个字段
                byte[] inner = new byte[i - valStart];
                System.arraycopy(b, valStart, inner, 0, inner.length);
                byte[] nv = rewrite(inner, path, d + 1);
                writeVarint(out, key);
                writeVarint(out, nv.length);
                out.write(nv, 0, nv.length);
            } else {
                out.write(b, start, i - start);
            }
        }
        return out.toByteArray();
    }

    private static long[] varint(byte[] b, int i) {
        long v = 0;
        int s = 0;
        while (true) {
            int x = b[i++] & 0xff;
            v |= (long) (x & 0x7f) << s;
            s += 7;
            if ((x & 0x80) == 0) return new long[]{v, i};
        }
    }

    private static void writeVarint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7fL) != 0) {
            o.write((int) ((v & 0x7f) | 0x80));
            v >>>= 7;
        }
        o.write((int) v);
    }
}
