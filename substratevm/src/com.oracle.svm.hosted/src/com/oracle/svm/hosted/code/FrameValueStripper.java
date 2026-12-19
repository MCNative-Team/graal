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
package com.oracle.svm.hosted.code;

import java.util.IdentityHashMap;
import java.util.Map;

import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.hosted.image.NativeImageCodeCache;
import com.oracle.svm.hosted.meta.HostedMethod;

import jdk.graal.compiler.code.CompilationResult;
import jdk.vm.ci.code.BytecodeFrame;
import jdk.vm.ci.code.DebugInfo;
import jdk.vm.ci.code.site.Call;
import jdk.vm.ci.code.site.ImplicitExceptionDispatch;
import jdk.vm.ci.code.site.Infopoint;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaValue;

/**
 * Drops the values of locals, stack slots and locks from the debug information of a compilation
 * when the image will not contain them, right after the method is compiled.
 * <p>
 * Compilation results are kept until all methods are compiled and the code is laid out, and their
 * frame values ({@link BytecodeFrame#values}, slot kinds and virtual objects) are most of their
 * size. The frame-info encoder only uses the values of infopoints for which
 * {@link NativeImageCodeCache#requiresLocalValues} holds, such as deoptimization entries. For all
 * others it encodes only method, bci and flags of each frame, which the stripped copies keep, as
 * well as the reference maps and callee-save information.
 */
final class FrameValueStripper {
    private static final JavaValue[] NO_VALUES = new JavaValue[0];
    private static final JavaKind[] NO_SLOT_KINDS = new JavaKind[0];

    private FrameValueStripper() {
    }

    /** Native debug information and source-level debugging describe locals with these values. */
    static boolean isEnabled() {
        return !SubstrateOptions.useDebugInfoGeneration() && !SubstrateOptions.getSourceLevelDebug();
    }

    static void strip(HostedMethod method, CompilationResult compilation) {
        /* Copies of caller frames are shared like the originals, which are shared between infopoints. */
        Map<BytecodeFrame, BytecodeFrame> strippedFrames = new IdentityHashMap<>();
        compilation.replaceInfopoints(infopoint -> {
            DebugInfo debugInfo = infopoint.debugInfo;
            if (debugInfo == null || !debugInfo.hasFrame()) {
                return infopoint;
            }
            Class<?> kind = infopoint.getClass();
            if (kind != Call.class && kind != Infopoint.class && kind != ImplicitExceptionDispatch.class) {
                return infopoint;
            }
            boolean isDeoptEntry = DeoptimizationUtils.isDeoptEntry(method, compilation, infopoint);
            if (NativeImageCodeCache.requiresLocalValues(method, infopoint, isDeoptEntry)) {
                return infopoint;
            }
            DebugInfo stripped = new DebugInfo(strip(debugInfo.frame(), strippedFrames));
            stripped.setReferenceMap(debugInfo.getReferenceMap());
            stripped.setCalleeSaveInfo(debugInfo.getCalleeSaveInfo());
            if (infopoint instanceof Call call) {
                return new Call(call.target, call.pcOffset, call.size, call.direct, stripped);
            } else if (infopoint instanceof ImplicitExceptionDispatch dispatch) {
                return new ImplicitExceptionDispatch(dispatch.pcOffset, dispatch.dispatchOffset, stripped);
            } else {
                return new Infopoint(infopoint.pcOffset, stripped, infopoint.reason);
            }
        });
    }

    private static BytecodeFrame strip(BytecodeFrame frame, Map<BytecodeFrame, BytecodeFrame> strippedFrames) {
        BytecodeFrame result = strippedFrames.get(frame);
        if (result == null) {
            BytecodeFrame caller = frame.caller() == null ? null : strip(frame.caller(), strippedFrames);
            if (frame.rethrowException) {
                /* Such a frame has exactly the exception on its stack, see the BytecodeFrame constructor. */
                result = new BytecodeFrame(caller, frame.getMethod(), frame.getBCI(), true, frame.duringCall, new JavaValue[]{frame.getStackValue(0)},
                                new JavaKind[]{frame.getStackValueKind(0)}, 0, 1, 0);
            } else {
                result = new BytecodeFrame(caller, frame.getMethod(), frame.getBCI(), false, frame.duringCall, NO_VALUES, NO_SLOT_KINDS, 0, 0, 0);
            }
            strippedFrames.put(frame, result);
        }
        return result;
    }
}
