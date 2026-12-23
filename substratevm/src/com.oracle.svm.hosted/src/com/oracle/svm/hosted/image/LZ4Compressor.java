/*
 * Copyright (c) 2026, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.svm.hosted.image;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

import com.oracle.svm.core.os.LZ4Decoder;

/**
 * Compressor for the LZ4 block format that favors a small output over compression speed. It searches
 * hash chains for the longest match, and defers a match by one byte if that gives a longer one.
 */
final class LZ4Compressor {
    private static final int MIN_MATCH = LZ4Decoder.MIN_MATCH;
    private static final int MAX_DISTANCE = 0xFFFF;
    private static final int WINDOW_MASK = 0xFFFF;
    private static final int HASH_BITS = 16;
    private static final int MAX_ATTEMPTS = 256;

    /* The format requires that a block ends with literals. */
    private static final int LAST_LITERALS = 5;
    private static final int MATCH_START_LIMIT = 12;

    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private final byte[] src;
    private final int start;
    private final int end;
    private final byte[] dst;
    private int dstPos;

    /** The most recent position for each hash, or -1. */
    private final int[] head = new int[1 << HASH_BITS];
    /** The previous position with the same hash, for each position in the window. */
    private final int[] previous = new int[WINDOW_MASK + 1];
    private int nextToInsert;

    private int matchPosition;

    private LZ4Compressor(byte[] src, int start, int length) {
        this.src = src;
        this.start = start;
        this.end = start + length;
        this.dst = new byte[length + length / 255 + 16];
        this.nextToInsert = start;
        Arrays.fill(head, -1);
    }

    static byte[] compress(byte[] src, int start, int length) {
        return new LZ4Compressor(src, start, length).run();
    }

    private byte[] run() {
        int anchor = start;
        int pos = start;
        while (pos <= end - MATCH_START_LIMIT) {
            int length = findMatch(pos);
            if (length < MIN_MATCH) {
                pos++;
                continue;
            }
            int match = matchPosition;
            while (pos + 1 <= end - MATCH_START_LIMIT) {
                int nextLength = findMatch(pos + 1);
                if (nextLength <= length) {
                    break;
                }
                pos++;
                length = nextLength;
                match = matchPosition;
            }
            writeSequence(anchor, pos - anchor, pos - match, length);
            pos += length;
            anchor = pos;
        }
        writeLiterals(anchor, end - anchor, 0);
        return Arrays.copyOf(dst, dstPos);
    }

    private int hash(int pos) {
        return ((int) INT.get(src, pos) * -1640531535) >>> (32 - HASH_BITS);
    }

    /** Returns the length of the longest match and sets {@link #matchPosition}. */
    private int findMatch(int pos) {
        for (; nextToInsert < pos; nextToInsert++) {
            int h = hash(nextToInsert);
            previous[nextToInsert & WINDOW_MASK] = head[h];
            head[h] = nextToInsert;
        }

        int maxLength = end - LAST_LITERALS - pos;
        int bestLength = MIN_MATCH - 1;
        int candidate = head[hash(pos)];
        for (int i = 0; i < MAX_ATTEMPTS && candidate >= 0 && pos - candidate <= MAX_DISTANCE; i++) {
            if (src[candidate + bestLength] == src[pos + bestLength]) {
                int length = matchLength(candidate, pos, maxLength);
                if (length > bestLength) {
                    bestLength = length;
                    matchPosition = candidate;
                    if (length == maxLength) {
                        break;
                    }
                }
            }
            int next = previous[candidate & WINDOW_MASK];
            assert next < candidate;
            candidate = next;
        }
        return bestLength;
    }

    private int matchLength(int a, int b, int maxLength) {
        int length = 0;
        while (length <= maxLength - Long.BYTES) {
            long difference = (long) LONG.get(src, a + length) ^ (long) LONG.get(src, b + length);
            if (difference != 0) {
                return length + (Long.numberOfTrailingZeros(difference) >>> 3);
            }
            length += Long.BYTES;
        }
        while (length < maxLength && src[a + length] == src[b + length]) {
            length++;
        }
        return length;
    }

    private void writeSequence(int literalsStart, int literals, int distance, int matchLength) {
        int length = matchLength - MIN_MATCH;
        writeLiterals(literalsStart, literals, Math.min(length, 15));
        dst[dstPos++] = (byte) distance;
        dst[dstPos++] = (byte) (distance >>> 8);
        writeExtendedLength(length);
    }

    private void writeLiterals(int literalsStart, int literals, int matchToken) {
        dst[dstPos++] = (byte) (Math.min(literals, 15) << 4 | matchToken);
        writeExtendedLength(literals);
        System.arraycopy(src, literalsStart, dst, dstPos, literals);
        dstPos += literals;
    }

    private void writeExtendedLength(int length) {
        if (length >= 15) {
            int remaining = length - 15;
            for (; remaining >= 255; remaining -= 255) {
                dst[dstPos++] = (byte) 255;
            }
            dst[dstPos++] = (byte) remaining;
        }
    }
}
