/*
 * Copyright (c) 2023, 2026, Oracle and/or its affiliates. All rights reserved.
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

import java.lang.reflect.Modifier;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Function;

import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.word.WordBase;

import com.oracle.svm.core.SubstrateMetadata;
import com.oracle.svm.core.SubstrateOptions;
import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.hub.crema.CremaSupport;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.guest.staging.core.hub.DynamicHubProvider;
import com.oracle.svm.core.hub.registry.SymbolsSupport;
import com.oracle.svm.espresso.classfile.descriptors.Name;
import com.oracle.svm.espresso.classfile.descriptors.Symbol;
import com.oracle.svm.espresso.classfile.descriptors.Type;
import com.oracle.svm.espresso.classfile.descriptors.TypeSymbols;
import com.oracle.svm.shared.util.SubstrateUtil;
import com.oracle.svm.shared.util.VMError;

import jdk.vm.ci.meta.Assumptions;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.UnresolvedJavaType;

/**
 * Represents a primitive or reference resolved Java type, including additional capabilities of the
 * closed world e.g. instantiable, instantiated, effectively final ...
 */
public abstract class InterpreterResolvedJavaType extends InterpreterAnnotated implements ResolvedJavaType, CremaTypeAccess, SubstrateMetadata, DynamicHubProvider {
    public static final InterpreterResolvedJavaType[] EMPTY_ARRAY = new InterpreterResolvedJavaType[0];

    private final Symbol<Type> type;

    private String name;

    /**
     * The corresponding class for this type.
     * <p>
     * Note that this can be {@code null} when this instance represents a type from another JVM as
     * in the case of the JDWP server process/isolate. See
     * {@link InterpreterResolvedObjectType#createWithOpaqueClass}.
     */
    protected final Class<?> clazz;
    private final JavaConstant clazzConstant;
    private final boolean isWordType;
    private volatile boolean methodEnterEventEnabled;
    private volatile boolean methodExitEventEnabled;

    // TODO move to crema once GR-71517 is resolved
    private volatile ResolvedJavaType ristrettoType;
    private static final AtomicReferenceFieldUpdater<InterpreterResolvedJavaType, ResolvedJavaType> RISTRETTO_TYPE_UPDATER = AtomicReferenceFieldUpdater
                    .newUpdater(InterpreterResolvedJavaType.class, ResolvedJavaType.class, "ristrettoType");

    // Only called at build time universe creation.
    @Platforms(Platform.HOSTED_ONLY.class)
    protected InterpreterResolvedJavaType(Symbol<Type> type, Class<?> javaClass) {
        this.type = MetadataUtil.requireNonNull(type);
        this.clazzConstant = null;
        this.clazz = MetadataUtil.requireNonNull(javaClass);
        this.isWordType = WordBase.class.isAssignableFrom(javaClass);
    }

    // Called by the interpreter.
    protected InterpreterResolvedJavaType(Symbol<Type> type, Class<?> javaClass, boolean isWordType) {
        this.type = MetadataUtil.requireNonNull(type);
        this.clazzConstant = null;
        this.clazz = MetadataUtil.requireNonNull(javaClass);
        this.isWordType = isWordType;
    }

    protected InterpreterResolvedJavaType(Symbol<Type> type, JavaConstant clazzConstant, boolean isWordType) {
        this.type = MetadataUtil.requireNonNull(type);
        this.clazzConstant = MetadataUtil.requireNonNull(clazzConstant);
        this.clazz = null;
        this.isWordType = isWordType;
    }

    public ResolvedJavaType getRistrettoType(Function<InterpreterResolvedJavaType, ResolvedJavaType> ristrettoTypeSupplier) {
        if (this.ristrettoType != null) {
            return this.ristrettoType;
        }
        /*
         * We allow concurrent allocation of a ristretto type per interpreter type. Eventually
         * however we CAS on the pointer in the interpreter representation, if another thread was
         * faster return its type.
         */
        return getOrSetRistrettoType(ristrettoTypeSupplier.apply(this));
    }

    private ResolvedJavaType getOrSetRistrettoType(ResolvedJavaType newRistrettoType) {
        if (RISTRETTO_TYPE_UPDATER.compareAndSet(this, null, newRistrettoType)) {
            return newRistrettoType;
        }
        var rType = this.ristrettoType;
        assert rType != null : "If CAS for null fails must have written a type already";
        return rType;
    }

    @Override
    public final String getName() {
        if (SubstrateUtil.HOSTED) {
            return type.toString();
        }
        String result = name;
        if (result == null) {
            result = type.toString();
            name = result;
        }
        return result;
    }

    // This is only here for performance, otherwise the clazzConstant must be unwrapped every time.
    public final Class<?> getJavaClass() {
        return MetadataUtil.requireNonNull(clazz);
    }

    public static InterpreterResolvedJavaType fromClass(Class<?> javaClass) {
        return (InterpreterResolvedJavaType) DynamicHubUtils.getInterpreterType(DynamicHub.fromClass(javaClass));
    }

    @Override
    public final DynamicHub getHub() {
        return DynamicHub.fromClass(getJavaClass());
    }

    @Override
    public final TypeCheckInfo getTypeCheckInfo() {
        DynamicHub hub = getHub();
        return new TypeCheckInfo(hub.getTypeCheckStart(), hub.getTypeCheckRange(), hub.getTypeCheckSlot());
    }

    public final boolean isWordType() {
        return isWordType;
    }

    @Override
    public final boolean isPrimitive() {
        return this instanceof InterpreterResolvedPrimitiveType;
    }

    @Override
    public final boolean isInterface() {
        return Modifier.isInterface(getModifiers());
    }

    @Override
    public final boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null || this.getClass() != obj.getClass()) {
            return false;
        }
        if (obj instanceof InterpreterResolvedJavaType that) {
            if (this.clazz != null) {
                return this.clazz == that.clazz;
            }
            // We have no access to the classes (debugger side), only opaque constants.
            assert this.clazzConstant != null && that.clazzConstant != null;
            return this.clazzConstant.equals(that.clazzConstant);
        } else {
            return false;
        }
    }

    @Override
    public final int hashCode() {
        return type.hashCode();
    }

    @Override
    public final String toString() {
        return "InterpreterResolvedJavaType<" + getName() + ">";
    }

    public void toggleMethodEnterEvent(boolean enable) {
        methodEnterEventEnabled = enable;
    }

    public void toggleMethodExitEvent(boolean enable) {
        methodExitEventEnabled = enable;
    }

    public boolean isMethodEnterEvent() {
        return methodEnterEventEnabled;
    }

    public boolean isMethodExitEvent() {
        return methodExitEventEnabled;
    }

    @Override
    public boolean isJavaLangObject() {
        return ResolvedJavaType.super.isJavaLangObject();
    }

    @Override
    public Symbol<Name> getSymbolicName() {
        // This is assumed to be low-traffic
        return SymbolsSupport.getNames().getOrCreate(TypeSymbols.toClassNameEntry(type));
    }

    @Override
    public Symbol<Type> getSymbolicType() {
        return type;
    }

    @Override
    public final boolean isAssignableFrom(InterpreterResolvedJavaType other) {
        return clazz.isAssignableFrom(other.clazz);
    }

    @Override
    public final boolean hasSameDefiningClassLoader(InterpreterResolvedJavaType other) {
        return this.getClassLoader() == other.getClassLoader();
    }

    public final ClassLoader getClassLoader() {
        return getHub().getClassLoader();
    }

    @Override
    public abstract InterpreterResolvedJavaMethod[] getDeclaredMethods(boolean forceLink);

    @Override
    public abstract InterpreterResolvedJavaMethod[] getDeclaredConstructors(boolean forceLink);

    /**
     * Resolves the target using the same metadata shape that interpreter dispatch uses.
     */
    private InterpreterResolvedJavaMethod resolveMethod(InterpreterResolvedJavaMethod method) {
        /*
         * This query asks which implementation a concrete receiver class would dispatch to for the
         * seed method. Interface types do not own such a class dispatch table, and unrelated
         * receiver classes may have an arbitrary method at the same vtable index.
         */
        if (isInterface() || !method.getDeclaringClass().isAssignableFrom(this)) {
            return null;
        }
        if (method.canBeStaticallyBound()) {
            return method;
        }
        if (method.hasDispatchIndex()) {
            /*
             * Virtual and interface methods publish a dispatch index into the runtime-loaded
             * receiver's interpreter vtable.
             */
            return resolveInterpreterDispatch(method);
        }
        if (method.isDevirtualized()) {
            return method.devirtualizationTarget();
        }
        return null;
    }

    private InterpreterResolvedJavaMethod resolveInterpreterDispatch(InterpreterResolvedJavaMethod method) {
        if (isArray()) {
            /*
             * Interpreter virtual dispatch keeps array receivers on the seed method because arrays
             * do not have an interpreter vtable.
             */
            return method;
        }
        if (!(this instanceof InterpreterResolvedObjectType receiverType)) {
            return null;
        }
        /*
         * Interface dispatch indices are relative to the receiver's interface table in open type
         * world images; closed type world images and virtual dispatch already use direct vtable
         * indices.
         */
        int vtableIndex = method.getVTableIndex();
        if (!SubstrateOptions.useClosedTypeWorldHubLayout() && method.getDeclaringClass().isInterface()) {
            vtableIndex += receiverType.determineITableStartingIndex(method.getDeclaringClass());
        }
        return receiverType.lookupVTableEntry(vtableIndex);
    }

    @Override
    public final boolean isMagicAccessor() {
        return false;
    }

    @Override
    public final boolean isConcrete() {
        return ResolvedJavaType.super.isConcrete();
    }

    @Override
    public final boolean hasFinalizer() {
        for (ResolvedJavaType cur = this; cur != null && !cur.isJavaLangObject(); cur = cur.getSuperclass()) {
            if (cur.getName().equals("Ljava/lang/Enum;")) {
                continue;
            }
            for (ResolvedJavaMethod method : cur.getDeclaredMethods(false)) {
                if (!method.isStatic() && method.getName().equals("finalize") && method.getSignature().getParameterCount(false) == 0) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public final Assumptions.AssumptionResult<Boolean> hasFinalizableSubclass() {
        return new Assumptions.AssumptionResult<>(true);
    }

    @Override
    public final boolean isInstanceClass() {
        return !isArray() && !isInterface() && !isPrimitive();
    }

    @Override
    public final boolean isEnum() {
        return getJavaClass().isEnum();
    }

    @Override
    public final boolean isRecord() {
        return getJavaClass().isRecord();
    }

    @Override
    public final boolean isInitialized() {
        return DynamicHub.fromClass(clazz).isInitialized();
    }

    @Override
    public final void initialize() {
        DynamicHub.fromClass(getJavaClass()).ensureInitialized();
    }

    @Override
    public final boolean isLinked() {
        return DynamicHub.fromClass(clazz).getClassInitializationInfo().isLinked();
    }

    @Override
    public void link() {
        if (!DynamicHub.fromClass(clazz).isLinked()) {
            VMError.guarantee(!DynamicHub.fromClass(clazz).isRuntimeLoaded(), "Should have gone to the Crema resolved type implementation.");
            throw new LinkageError(MetadataUtil.fmt("Cannot link an AOT type at runtime: %s", this));
        }
    }

    @Override
    public final boolean isInstance(JavaConstant obj) {
        if (obj.isNull() || obj.getJavaKind() != jdk.vm.ci.meta.JavaKind.Object) {
            return false;
        }
        Object value = obj instanceof ReferenceConstant<?> reference ? reference.getReferent() : com.oracle.svm.core.meta.SubstrateObjectConstant.asObject(obj);
        return getJavaClass().isInstance(value);
    }

    @Override
    public abstract ResolvedJavaType getSingleImplementor();

    @Override
    public final ResolvedJavaType findLeastCommonAncestor(ResolvedJavaType otherType) {
        if (otherType.isPrimitive() || isPrimitive()) {
            return null;
        }
        if (otherType.isAssignableFrom(this)) {
            return otherType;
        }
        if (isAssignableFrom(otherType)) {
            return this;
        }
        if (isArray() && otherType.isArray() && !getComponentType().isPrimitive() && !otherType.getComponentType().isPrimitive()) {
            return getComponentType().findLeastCommonAncestor(otherType.getComponentType()).getArrayClass();
        }
        if (isInterface() || otherType.isInterface() || isArray() || otherType.isArray()) {
            return fromClass(Object.class);
        }
        for (ResolvedJavaType cur = getSuperclass(); cur != null; cur = cur.getSuperclass()) {
            if (cur.isAssignableFrom(otherType)) {
                return cur;
            }
        }
        return fromClass(Object.class);
    }

    @Override
    public abstract Assumptions.AssumptionResult<ResolvedJavaType> findLeafConcreteSubtype();

    @Override
    public final ResolvedJavaType resolve(ResolvedJavaType accessingClass) {
        return this;
    }

    @Override
    public final ResolvedJavaMethod resolveMethod(ResolvedJavaMethod method, ResolvedJavaType callerType) {
        if (method instanceof InterpreterResolvedJavaMethod interpreterMethod) {
            if (this instanceof CremaResolvedObjectType && !isLinked() && !isResolvedWithoutLinking(method)) {
                return null;
            }
            InterpreterResolvedJavaMethod result = resolveMethod(interpreterMethod);
            if ((result == null || !isDeclared(result)) && clazz != null) {
                result = resolveMethodInHierarchy(interpreterMethod);
            }
            return result;
        }
        return null;
    }

    private boolean isResolvedWithoutLinking(ResolvedJavaMethod method) {
        return method.isConstructor() || (method.isConcrete() && method.isPublic() && method.getDeclaringClass().equals(this));
    }

    private static boolean isDeclared(InterpreterResolvedJavaMethod method) {
        if (method.getDeclaringClass() instanceof InterpreterResolvedObjectType holder) {
            for (InterpreterResolvedJavaMethod declared : holder.getAllDeclaredMethods()) {
                if (declared == method) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private InterpreterResolvedJavaMethod resolveMethodInHierarchy(InterpreterResolvedJavaMethod method) {
        if (isInterface() || isPrimitive() || method.isStatic() || method.isConstructor() || method.isClassInitializer() || !method.getDeclaringClass().isAssignableFrom(this)) {
            return null;
        }
        String name = method.getName();
        String descriptor = method.getSignature().toMethodDescriptor();
        ResolvedJavaType start = isArray() ? fromClass(Object.class) : this;
        for (ResolvedJavaType cur = start; cur != null; cur = cur.getSuperclass()) {
            for (ResolvedJavaMethod candidate : cur.getDeclaredMethods(false)) {
                if (!candidate.isStatic() && candidate.getName().equals(name) && candidate.getSignature().toMethodDescriptor().equals(descriptor) &&
                                (!candidate.isPrivate() || cur.equals(method.getDeclaringClass()))) {
                    return (InterpreterResolvedJavaMethod) candidate;
                }
            }
        }
        java.util.ArrayDeque<ResolvedJavaType> worklist = new java.util.ArrayDeque<>();
        java.util.Set<ResolvedJavaType> seen = new java.util.HashSet<>();
        for (ResolvedJavaType cur = start; cur != null; cur = cur.getSuperclass()) {
            worklist.addAll(List.of(cur.getInterfaces()));
        }
        InterpreterResolvedJavaMethod abstractMatch = null;
        while (!worklist.isEmpty()) {
            ResolvedJavaType itf = worklist.poll();
            if (!seen.add(itf)) {
                continue;
            }
            for (ResolvedJavaMethod candidate : itf.getDeclaredMethods(false)) {
                if (!candidate.isStatic() && !candidate.isPrivate() && candidate.getName().equals(name) && candidate.getSignature().toMethodDescriptor().equals(descriptor)) {
                    if (!candidate.isAbstract()) {
                        return (InterpreterResolvedJavaMethod) candidate;
                    }
                    if (abstractMatch == null) {
                        abstractMatch = (InterpreterResolvedJavaMethod) candidate;
                    }
                }
            }
            worklist.addAll(List.of(itf.getInterfaces()));
        }
        return abstractMatch;
    }

    @Override
    public abstract Assumptions.AssumptionResult<ResolvedJavaMethod> findUniqueConcreteMethod(ResolvedJavaMethod method);

    @Override
    public ResolvedJavaType lookupType(UnresolvedJavaType unresolvedJavaType, boolean resolve) {
        try {
            Class<?> resolved = resolve ? CremaSupport.singleton().resolveOrThrow(unresolvedJavaType, this) : CremaSupport.singleton().resolveOrNull(unresolvedJavaType, this);
            return resolved == null ? null : fromClass(resolved);
        } catch (LinkageError e) {
            return null;
        }
    }

    @Override
    public final InterpreterResolvedObjectType getArrayClass() {
        DynamicHub arrayHub = DynamicHub.fromClass(clazz).getOrCreateArrayHub();
        return (InterpreterResolvedObjectType) DynamicHubUtils.getInterpreterType(arrayHub);
    }

    @Override
    public final boolean isLocal() {
        return getJavaClass().isLocalClass();
    }

    @Override
    public final boolean isMember() {
        return getJavaClass().isMemberClass();
    }

    @Override
    public final ResolvedJavaType getEnclosingType() {
        Class<?> enclosing = getJavaClass().getEnclosingClass();
        return enclosing == null ? null : fromClass(enclosing);
    }

    @Override
    public ResolvedJavaMethod getEnclosingMethod() {
        Class<?> c = getJavaClass();
        java.lang.reflect.Executable enclosing = c.getEnclosingMethod();
        if (enclosing == null) {
            enclosing = c.getEnclosingConstructor();
        }
        return enclosing == null ? null : CremaMethodAccess.toJVMCI(enclosing);
    }

    @Override
    public InterpreterResolvedJavaMethod[] getDeclaredConstructors() {
        return getDeclaredConstructors(true);
    }

    @Override
    public InterpreterResolvedJavaMethod[] getDeclaredMethods() {
        return getDeclaredMethods(true);
    }

    @Override
    public List<ResolvedJavaMethod> getAllMethods(boolean forceLink) {
        List<ResolvedJavaMethod> result = new java.util.ArrayList<>(List.of(getDeclaredMethods(forceLink)));
        result.addAll(List.of(getDeclaredConstructors(forceLink)));
        ResolvedJavaMethod clinit = getClassInitializer();
        if (clinit != null) {
            result.add(clinit);
        }
        return result;
    }

    @Override
    public ResolvedJavaMethod getClassInitializer() {
        return null;
    }

    @Override
    public final boolean isCloneableWithAllocation() {
        return (isArray() || isInstanceClass()) && Cloneable.class.isAssignableFrom(getJavaClass());
    }

    @Override
    public ResolvedJavaType[] getDeclaredTypes() {
        Class<?>[] declared = getJavaClass().getDeclaredClasses();
        List<ResolvedJavaType> result = new java.util.ArrayList<>(declared.length);
        for (Class<?> c : declared) {
            if (c.isMemberClass()) {
                result.add(fromClass(c));
            }
        }
        return result.toArray(new ResolvedJavaType[0]);
    }

}
