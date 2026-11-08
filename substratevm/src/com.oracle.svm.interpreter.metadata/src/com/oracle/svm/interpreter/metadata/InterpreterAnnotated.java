/*
 * Copyright (c) 2023, 2023, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter.metadata;

import java.util.function.Function;

import com.oracle.svm.shared.util.VMError;

import jdk.vm.ci.meta.annotation.Annotated;
import jdk.vm.ci.meta.annotation.AnnotationsInfo;

public class InterpreterAnnotated implements Annotated {

    public enum AnnotationsKind {
        DECLARED,
        TYPE,
        PARAMETER,
        DEFAULT
    }

    public interface AnnotationsSource {
        AnnotationsInfo get(InterpreterAnnotated element, AnnotationsKind kind);

        default <T> T parseDeclared(InterpreterAnnotated element, Function<AnnotationsInfo, T> parser) {
            return parser.apply(get(element, AnnotationsKind.DECLARED));
        }
    }

    private static volatile AnnotationsSource annotationsSource;

    public static void setAnnotationsSource(AnnotationsSource source) {
        annotationsSource = source;
    }

    protected final AnnotationsInfo annotationsInfo(AnnotationsKind kind) {
        AnnotationsSource source = annotationsSource;
        if (source == null) {
            throw VMError.intentionallyUnimplemented();
        }
        return source.get(this, kind);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getDeclaredAnnotationInfo(Function<AnnotationsInfo, T> parser) {
        AnnotationsSource source = annotationsSource;
        if (parser == null || source == null) {
            return (T) annotationsInfo(AnnotationsKind.DECLARED);
        }
        return source.parseDeclared(this, parser);
    }

    @Override
    public AnnotationsInfo getTypeAnnotationInfo() {
        return annotationsInfo(AnnotationsKind.TYPE);
    }
}
