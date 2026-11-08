/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package jdk.graal.compiler.hostvmaccess;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;

import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaRecordComponent;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.meta.SpeculationLog;

final class IsolatedMetaAccessProvider implements MetaAccessProvider {
    private final MetaAccessProvider delegate;
    private final ClassLoader guestLoader;

    IsolatedMetaAccessProvider(MetaAccessProvider delegate, ClassLoader guestLoader) {
        this.delegate = delegate;
        this.guestLoader = guestLoader;
    }

    Class<?> toGuest(Class<?> c) {
        if (c.isArray()) {
            Class<?> component = toGuest(c.getComponentType());
            return component == c.getComponentType() ? c : component.arrayType();
        }
        if (c.isPrimitive() || c.isHidden() || c.getClassLoader() == null || c.getClassLoader() == guestLoader || isJDKClass(c)) {
            return c;
        }
        Class<?> guest;
        try {
            guest = Class.forName(c.getName(), false, guestLoader);
        } catch (ClassNotFoundException e) {
            NoClassDefFoundError error = new NoClassDefFoundError(c.getName());
            error.initCause(e);
            throw error;
        }
        return guest;
    }

    private static boolean isJDKClass(Class<?> c) {
        return c.getModule().isNamed() && HostVMAccessBuilder.isSharedWithIsolatedGuest(c.getModule().getName());
    }

    private Class<?>[] toGuest(Class<?>[] classes) {
        Class<?>[] result = new Class<?>[classes.length];
        for (int i = 0; i < classes.length; i++) {
            result[i] = toGuest(classes[i]);
        }
        return result;
    }

    Executable toGuest(Executable e) {
        Class<?> holder = toGuest(e.getDeclaringClass());
        if (holder == e.getDeclaringClass()) {
            return e;
        }
        try {
            Class<?>[] parameterTypes = toGuest(e.getParameterTypes());
            return e instanceof Constructor<?> ? holder.getDeclaredConstructor(parameterTypes) : holder.getDeclaredMethod(e.getName(), parameterTypes);
        } catch (NoSuchMethodException ex) {
            throw new IllegalArgumentException("No guest copy of " + e, ex);
        }
    }

    Field toGuest(Field f) {
        Class<?> holder = toGuest(f.getDeclaringClass());
        if (holder == f.getDeclaringClass()) {
            return f;
        }
        try {
            return holder.getDeclaredField(f.getName());
        } catch (NoSuchFieldException ex) {
            throw new IllegalArgumentException("No guest copy of " + f, ex);
        }
    }

    @Override
    public ResolvedJavaType lookupJavaType(Class<?> clazz) {
        return delegate.lookupJavaType(toGuest(clazz));
    }

    @Override
    public ResolvedJavaMethod lookupJavaMethod(Executable reflectionMethod) {
        return delegate.lookupJavaMethod(toGuest(reflectionMethod));
    }

    @Override
    public ResolvedJavaField lookupJavaField(Field reflectionField) {
        return delegate.lookupJavaField(toGuest(reflectionField));
    }

    @Override
    public ResolvedJavaRecordComponent lookupJavaRecordComponent(RecordComponent recordComponent) {
        Class<?> holder = toGuest(recordComponent.getDeclaringRecord());
        if (holder != recordComponent.getDeclaringRecord()) {
            for (RecordComponent rc : holder.getRecordComponents()) {
                if (rc.getName().equals(recordComponent.getName())) {
                    return delegate.lookupJavaRecordComponent(rc);
                }
            }
        }
        return delegate.lookupJavaRecordComponent(recordComponent);
    }

    @Override
    public ResolvedJavaType lookupJavaType(JavaConstant constant) {
        return delegate.lookupJavaType(constant);
    }

    @Override
    public long getMemorySize(JavaConstant constant) {
        return delegate.getMemorySize(constant);
    }

    @Override
    public Signature parseMethodDescriptor(String methodDescriptor) {
        return delegate.parseMethodDescriptor(methodDescriptor);
    }

    @Override
    public JavaConstant encodeDeoptActionAndReason(DeoptimizationAction action, DeoptimizationReason reason, int debugId) {
        return delegate.encodeDeoptActionAndReason(action, reason, debugId);
    }

    @Override
    public JavaConstant encodeSpeculation(SpeculationLog.Speculation speculation) {
        return delegate.encodeSpeculation(speculation);
    }

    @Override
    public SpeculationLog.Speculation decodeSpeculation(JavaConstant constant, SpeculationLog speculationLog) {
        return delegate.decodeSpeculation(constant, speculationLog);
    }

    @Override
    public DeoptimizationReason decodeDeoptReason(JavaConstant constant) {
        return delegate.decodeDeoptReason(constant);
    }

    @Override
    public DeoptimizationAction decodeDeoptAction(JavaConstant constant) {
        return delegate.decodeDeoptAction(constant);
    }

    @Override
    public int decodeDebugId(JavaConstant constant) {
        return delegate.decodeDebugId(constant);
    }

    @Override
    public int getArrayBaseOffset(JavaKind elementKind) {
        return delegate.getArrayBaseOffset(elementKind);
    }

    @Override
    public int getArrayIndexScale(JavaKind elementKind) {
        return delegate.getArrayIndexScale(elementKind);
    }
}
