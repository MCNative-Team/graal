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
package com.oracle.svm.core.os;

import static com.oracle.svm.shared.Uninterruptible.CALLED_FROM_UNINTERRUPTIBLE_CODE;

import org.graalvm.word.Pointer;

import com.oracle.svm.shared.Uninterruptible;

/**
 * Decoder for the LZ4 block format. It does not access the image heap or allocate memory, so it can
 * be used before the image heap is available.
 */
public final class LZ4Decoder {
    public static final int MIN_MATCH = 4;

    private static final int TOKEN_LENGTH_MASK = 0xF;
    private static final int WORD = Long.BYTES;

    private LZ4Decoder() {
    }

    /**
     * Decompresses one block. Only accesses memory within the given bounds, even if the input is
     * malformed.
     *
     * @return true if the input was valid and decompressed to exactly {@code dstSize} bytes.
     */
    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    public static boolean decompress(Pointer src, int srcSize, Pointer dst, int dstSize) {
        int s = 0;
        int d = 0;
        while (s < srcSize) {
            int token = src.readByte(s++) & 0xFF;

            int literals = token >>> 4;
            if (literals == TOKEN_LENGTH_MASK) {
                int b;
                do {
                    if (s >= srcSize || literals > dstSize) {
                        return false;
                    }
                    b = src.readByte(s++) & 0xFF;
                    literals += b;
                } while (b == 0xFF);
            }
            if (literals > srcSize - s || literals > dstSize - d) {
                return false;
            }
            int literalsEnd = d + literals;
            if (literals <= srcSize - s - WORD && literals <= dstSize - d - WORD) {
                /* May write up to 7 bytes too many, which are overwritten later. */
                for (int i = 0; i < literals; i += WORD) {
                    dst.writeLong(d + i, src.readLong(s + i));
                }
            } else {
                for (int i = 0; i < literals; i++) {
                    dst.writeByte(d + i, src.readByte(s + i));
                }
            }
            s += literals;
            d = literalsEnd;
            if (s == srcSize) {
                /* The last sequence consists only of literals. */
                return d == dstSize;
            }

            if (srcSize - s < 2) {
                return false;
            }
            int distance = (src.readByte(s) & 0xFF) | ((src.readByte(s + 1) & 0xFF) << 8);
            s += 2;
            if (distance == 0 || distance > d) {
                return false;
            }

            int length = token & TOKEN_LENGTH_MASK;
            if (length == TOKEN_LENGTH_MASK) {
                int b;
                do {
                    if (s >= srcSize || length > dstSize) {
                        return false;
                    }
                    b = src.readByte(s++) & 0xFF;
                    length += b;
                } while (b == 0xFF);
            }
            length += MIN_MATCH;
            if (length > dstSize - d) {
                return false;
            }
            int matchEnd = d + length;
            if (length <= dstSize - d - 2 * WORD) {
                if (distance < WORD) {
                    /*
                     * The match overlaps with the word that we want to write. Copy the first bytes
                     * individually. After that, the data repeats at any multiple of the distance.
                     */
                    for (int i = 0; i < WORD; i++) {
                        dst.writeByte(d + i, dst.readByte(d + i - distance));
                    }
                    d += WORD;
                    int multiple = distance;
                    while (multiple < WORD) {
                        multiple += distance;
                    }
                    distance = multiple;
                }
                while (d < matchEnd) {
                    dst.writeLong(d, dst.readLong(d - distance));
                    d += WORD;
                }
            } else {
                while (d < matchEnd) {
                    dst.writeByte(d, dst.readByte(d - distance));
                    d++;
                }
            }
            d = matchEnd;
        }
        return false;
    }
}
