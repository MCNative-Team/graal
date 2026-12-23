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

import static com.oracle.svm.core.os.CompressedImageHeapProvider.BLOCK_SIZE;
import static com.oracle.svm.core.os.CompressedImageHeapProvider.IMAGE_HEAP_SIZE_OFFSET;
import static com.oracle.svm.core.os.CompressedImageHeapProvider.RELOCATABLE_OFFSET_OFFSET;
import static com.oracle.svm.core.os.CompressedImageHeapProvider.STORED_BLOCK_SIZES_OFFSET;
import static com.oracle.svm.core.os.CompressedImageHeapProvider.WRITABLE_END_OFFSET_OFFSET;
import static com.oracle.svm.core.os.CompressedImageHeapProvider.WRITABLE_OFFSET_OFFSET;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.stream.IntStream;

import com.oracle.svm.core.image.ImageHeapLayoutInfo;
import com.oracle.svm.core.os.CompressedImageHeapProvider;

import jdk.graal.compiler.core.common.NumUtil;

/** Creates the data that {@link CompressedImageHeapProvider} reads at run time. */
final class ImageHeapCompressor {
    private ImageHeapCompressor() {
    }

    static byte[] compress(byte[] imageHeap, ImageHeapLayoutInfo layout, ByteOrder byteOrder) {
        int blockCount = NumUtil.divideAndRoundUp(imageHeap.length, BLOCK_SIZE);
        byte[][] blocks = new byte[blockCount][];
        IntStream.range(0, blockCount).parallel().forEach(i -> {
            int start = i * BLOCK_SIZE;
            int size = Math.min(BLOCK_SIZE, imageHeap.length - start);
            byte[] compressed = LZ4Compressor.compress(imageHeap, start, size);
            blocks[i] = compressed.length < size ? compressed : Arrays.copyOfRange(imageHeap, start, start + size);
        });

        long size = STORED_BLOCK_SIZES_OFFSET + (long) blockCount * Integer.BYTES;
        for (byte[] block : blocks) {
            size += block.length;
        }
        ByteBuffer result = ByteBuffer.allocate(NumUtil.safeToInt(size)).order(byteOrder);
        long writableOffset = layout.getWritableOffset() - layout.getStartOffset();
        result.putLong(IMAGE_HEAP_SIZE_OFFSET, imageHeap.length);
        result.putLong(RELOCATABLE_OFFSET_OFFSET, layout.getReadOnlyRelocatableOffset() - layout.getStartOffset());
        result.putLong(WRITABLE_OFFSET_OFFSET, writableOffset);
        result.putLong(WRITABLE_END_OFFSET_OFFSET, writableOffset + layout.getWritableSize());
        result.position(STORED_BLOCK_SIZES_OFFSET);
        for (byte[] block : blocks) {
            result.putInt(block.length);
        }
        for (int i = 0; i < blockCount; i++) {
            result.put(blocks[i]);
            blocks[i] = null;
        }
        assert !result.hasRemaining();
        return result.array();
    }
}
