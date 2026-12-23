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

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;

import org.junit.Assert;
import org.junit.Test;

import com.oracle.svm.core.os.LZ4Decoder;
import com.oracle.svm.guest.staging.util.HostedByteBufferPointer;

public class LZ4CompressorTest {
    private static final int PADDING = 16;

    private static boolean decompress(byte[] compressed, byte[] result, int size) {
        return LZ4Decoder.decompress(new HostedByteBufferPointer(ByteBuffer.wrap(compressed), 0), compressed.length,
                        new HostedByteBufferPointer(ByteBuffer.wrap(result), 0), size);
    }

    private static byte[] checkRoundTrip(byte[] data) {
        /* Surround the input with other data to check that the compressor stays within bounds. */
        byte[] src = new byte[data.length + 2 * PADDING];
        System.arraycopy(data, 0, src, PADDING, data.length);
        byte[] compressed = LZ4Compressor.compress(src, PADDING, data.length);

        byte[] result = new byte[data.length + PADDING];
        Arrays.fill(result, data.length, result.length, (byte) 0x5A);
        Assert.assertTrue(decompress(compressed, result, data.length));
        Assert.assertArrayEquals(data, Arrays.copyOf(result, data.length));
        for (int i = data.length; i < result.length; i++) {
            Assert.assertEquals("write past the end", 0x5A, result[i]);
        }
        return compressed;
    }

    @Test
    public void smallSizes() {
        for (int size = 0; size < 100; size++) {
            checkRoundTrip(new byte[size]);
            byte[] random = new byte[size];
            new Random(size).nextBytes(random);
            checkRoundTrip(random);
        }
    }

    @Test
    public void repeatedPatterns() {
        for (int period = 1; period < 40; period++) {
            for (int size : new int[]{30, 64, 299, 5000}) {
                byte[] data = new byte[size];
                for (int i = 0; i < size; i++) {
                    data[i] = (byte) (i % period * 7);
                }
                checkRoundTrip(data);
            }
        }
    }

    @Test
    public void mixedData() {
        Random random = new Random(42);
        for (int round = 0; round < 50; round++) {
            byte[] data = new byte[200_000];
            int pos = 0;
            while (pos < data.length) {
                int length = Math.min(1 + random.nextInt(600), data.length - pos);
                if (pos == 0 || random.nextInt(3) == 0) {
                    for (int i = 0; i < length; i++) {
                        data[pos + i] = (byte) random.nextInt();
                    }
                } else {
                    int distance = 1 + random.nextInt(random.nextBoolean() ? Math.min(pos, 20) : pos);
                    for (int i = 0; i < length; i++) {
                        data[pos + i] = data[pos + i - distance];
                    }
                }
                pos += length;
            }
            Assert.assertTrue(checkRoundTrip(data).length < data.length);
        }
    }

    @Test
    public void malformedInput() {
        byte[] data = new byte[2000];
        Random random = new Random(7);
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) random.nextInt(4);
        }
        byte[] compressed = checkRoundTrip(data);
        for (int length = 0; length < compressed.length; length++) {
            Assert.assertFalse(decompress(Arrays.copyOf(compressed, length), new byte[data.length], data.length));
        }
        /* Must not access memory out of bounds, which would throw an exception here. */
        for (int round = 0; round < 20_000; round++) {
            byte[] corrupted = compressed.clone();
            for (int i = 0; i < 3; i++) {
                corrupted[random.nextInt(corrupted.length)] = (byte) random.nextInt();
            }
            decompress(corrupted, new byte[data.length], data.length);
        }
    }
}
