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

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.word.Pointer;
import org.graalvm.word.UnsignedWord;
import org.graalvm.word.impl.Word;

import com.oracle.svm.core.Isolates;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.feature.InternalFeature;
import com.oracle.svm.guest.staging.c.CGlobalData;
import com.oracle.svm.guest.staging.c.CGlobalDataFactory;
import com.oracle.svm.guest.staging.c.function.CEntryPointErrors;
import com.oracle.svm.guest.staging.core.UnmanagedMemoryUtil;
import com.oracle.svm.shared.Uninterruptible;
import com.oracle.svm.shared.feature.AutomaticallyRegisteredFeature;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.AllAccess;
import com.oracle.svm.shared.singletons.traits.BuiltinTraits.SingleLayer;
import com.oracle.svm.shared.singletons.traits.SingletonLayeredInstallationKind.InitialLayerOnly;
import com.oracle.svm.shared.singletons.traits.SingletonTraits;

/**
 * Image heap provider for {@link SubstrateOptions#CompressImageHeap}, which decompresses the image
 * heap into newly committed memory for each isolate.
 *
 * The image contains the heap in two sections:
 * <ul>
 * <li>A read-only section with the compressed heap, see the layout below. The relocatable partition
 * is filled with zeros there.</li>
 * <li>The regular image heap section, which has only the relocatable partition because the dynamic
 * linker needs to patch it. Of the image heap symbols in {@link Isolates}, only
 * {@link Isolates#IMAGE_HEAP_RELOCATABLE_BEGIN} and {@link Isolates#IMAGE_HEAP_RELOCATABLE_END}
 * exist.</li>
 * </ul>
 *
 * Layout of the compressed section. All offsets are relative to the start of the uncompressed image
 * heap:
 *
 * <pre>
 * long imageHeapSize;
 * long relocatableOffset;
 * long writableOffset;
 * long writableEndOffset;
 * int  storedBlockSizes[ceil(imageHeapSize / BLOCK_SIZE)];
 * byte blocks[];
 * </pre>
 *
 * Every block holds {@link #BLOCK_SIZE} bytes of the image heap, except for the last one, which can
 * be smaller. A block with a stored size that equals its uncompressed size is not compressed. Other
 * blocks are in the format that {@link LZ4Decoder} expects.
 */
@SingletonTraits(access = AllAccess.class, layeredCallbacks = SingleLayer.class, layeredInstallationKind = InitialLayerOnly.class)
public class CompressedImageHeapProvider extends AbstractCopyingImageHeapProvider {
    public static final String COMPRESSED_IMAGE_HEAP_SYMBOL_NAME = "__svm_heap_compressed";
    private static final CGlobalData<Pointer> COMPRESSED_IMAGE_HEAP = CGlobalDataFactory.forSymbol(COMPRESSED_IMAGE_HEAP_SYMBOL_NAME);

    public static final int BLOCK_SIZE = 4 * 1024 * 1024;

    public static final int IMAGE_HEAP_SIZE_OFFSET = 0;
    public static final int RELOCATABLE_OFFSET_OFFSET = 8;
    public static final int WRITABLE_OFFSET_OFFSET = 16;
    public static final int WRITABLE_END_OFFSET_OFFSET = 24;
    public static final int STORED_BLOCK_SIZES_OFFSET = 32;

    @Uninterruptible(reason = CALLED_FROM_UNINTERRUPTIBLE_CODE, mayBeInlined = true)
    static UnsignedWord getUncompressedImageHeapSize() {
        return COMPRESSED_IMAGE_HEAP.get().readWord(IMAGE_HEAP_SIZE_OFFSET);
    }

    @Override
    @Uninterruptible(reason = "Called during isolate initialization.")
    protected int initializeImageHeap(Pointer imageHeap, UnsignedWord pageSize) {
        Pointer header = COMPRESSED_IMAGE_HEAP.get();
        /* The base class only needs the distances between the image heap symbols. */
        Word heapBegin = Word.zero();
        Word writableBegin = header.readWord(WRITABLE_OFFSET_OFFSET);
        Word writableEnd = header.readWord(WRITABLE_END_OFFSET_OFFSET);
        return initializeImageHeapByCopying(imageHeap, getImageHeapSizeInFile(), pageSize, heapBegin, writableBegin, writableEnd);
    }

    @Override
    @Uninterruptible(reason = "Called during isolate initialization.")
    protected int copyMemory(Pointer loadedImageHeap, UnsignedWord imageHeapSize, Pointer newImageHeap) {
        Pointer header = COMPRESSED_IMAGE_HEAP.get();
        long remaining = imageHeapSize.rawValue();
        long blockCount = (remaining + BLOCK_SIZE - 1) / BLOCK_SIZE;
        Pointer storedSize = header.add(STORED_BLOCK_SIZES_OFFSET);
        Pointer src = storedSize.add(Word.unsigned(blockCount * Integer.BYTES));
        Pointer dst = newImageHeap;
        while (remaining > 0) {
            int size = remaining < BLOCK_SIZE ? (int) remaining : BLOCK_SIZE;
            int stored = storedSize.readInt(0);
            if (stored == size) {
                UnmanagedMemoryUtil.copyForward(src, dst, Word.unsigned(size));
            } else if (!LZ4Decoder.decompress(src, stored, dst, size)) {
                return CEntryPointErrors.DECOMPRESS_HEAP_FAILED;
            }
            storedSize = storedSize.add(Integer.BYTES);
            src = src.add(stored);
            dst = dst.add(size);
            remaining -= size;
        }

        /* Copy the partition that was patched by the dynamic linker. */
        Pointer relocatableBegin = Isolates.IMAGE_HEAP_RELOCATABLE_BEGIN.get();
        UnsignedWord relocatableSize = Isolates.IMAGE_HEAP_RELOCATABLE_END.get().subtract(relocatableBegin);
        UnmanagedMemoryUtil.copyForward(relocatableBegin, newImageHeap.add(header.readWord(RELOCATABLE_OFFSET_OFFSET)), relocatableSize);
        return CEntryPointErrors.NO_ERROR;
    }
}

@AutomaticallyRegisteredFeature
class CompressedImageHeapFeature implements InternalFeature {
    @Override
    public boolean isInConfiguration(IsInConfigurationAccess access) {
        return SubstrateOptions.CompressImageHeap.getValue();
    }

    /** Must run before the features that register the platform-specific providers. */
    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        ImageSingletons.add(ImageHeapProvider.class, new CompressedImageHeapProvider());
    }
}
