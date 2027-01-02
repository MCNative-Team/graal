/*
 * Copyright (c) 2025, 2026, Oracle and/or its affiliates. All rights reserved.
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
package com.oracle.svm.interpreter;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.function.Consumer;

import org.graalvm.nativeimage.impl.ClassLoading;

import com.oracle.svm.core.hub.DynamicHubUtils;
import com.oracle.svm.core.hub.crema.CremaSupport;
import com.oracle.svm.core.hub.registry.SymbolsSupport;
import com.oracle.svm.core.methodhandles.Target_java_lang_invoke_MethodHandleNatives;
import com.oracle.svm.espresso.classfile.ConstantPool;
import com.oracle.svm.espresso.classfile.JavaKind;
import com.oracle.svm.espresso.classfile.ParserKlass;
import com.oracle.svm.espresso.classfile.attributes.BootstrapMethodsAttribute;
import com.oracle.svm.espresso.classfile.descriptors.Name;
import com.oracle.svm.espresso.classfile.descriptors.Signature;
import com.oracle.svm.espresso.classfile.descriptors.SignatureSymbols;
import com.oracle.svm.espresso.classfile.descriptors.Symbol;
import com.oracle.svm.espresso.classfile.descriptors.Type;
import com.oracle.svm.espresso.classfile.descriptors.TypeSymbols;
import com.oracle.svm.espresso.shared.meta.SignaturePolymorphicIntrinsic;
import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.interpreter.metadata.AccessChecks;
import com.oracle.svm.interpreter.metadata.CremaMethodAccess;
import com.oracle.svm.interpreter.metadata.CremaResolvedObjectType;
import com.oracle.svm.interpreter.metadata.InterpreterConstantPool;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedInvokeGenericJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.shared.util.VMError;

import com.oracle.svm.core.meta.SubstrateObjectConstant;
import com.oracle.svm.interpreter.metadata.Bytecodes;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaField;
import jdk.vm.ci.meta.JavaMethod;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.UnresolvedJavaField;
import jdk.vm.ci.meta.UnresolvedJavaMethod;
import jdk.vm.ci.meta.UnresolvedJavaType;

public final class RuntimeInterpreterConstantPool extends InterpreterConstantPool {

    private final BootstrapMethodsAttribute classFileBootstrapMethods;

    private final Consumer<InterpreterResolvedObjectType> resolutionListener;

    public RuntimeInterpreterConstantPool(InterpreterResolvedObjectType holder, ParserKlass parserKlass) {
        this(holder, parserKlass, null, null);
    }

    private RuntimeInterpreterConstantPool(InterpreterResolvedObjectType holder, ParserKlass parserKlass, BootstrapMethodsAttribute classFileBootstrapMethods,
                    Consumer<InterpreterResolvedObjectType> resolutionListener) {
        super(holder, parserKlass.getConstantPool());
        this.classFileBootstrapMethods = classFileBootstrapMethods;
        this.resolutionListener = resolutionListener;
        // pre-resolve the holder class so that hidden classes can resolve themselves
        cachedEntries[parserKlass.getThisKlassIndex()] = holder;
    }

    public static RuntimeInterpreterConstantPool forClassFile(InterpreterResolvedObjectType holder, ParserKlass parserKlass, Consumer<InterpreterResolvedObjectType> resolutionListener) {
        BootstrapMethodsAttribute bootstrapMethods = null;
        for (var attribute : parserKlass.getAttributes()) {
            if (attribute instanceof BootstrapMethodsAttribute bms) {
                bootstrapMethods = bms;
            }
        }
        return new RuntimeInterpreterConstantPool(holder, parserKlass, bootstrapMethods, resolutionListener);
    }

    @Override
    public InterpreterResolvedObjectType resolvedTypeAt(InterpreterResolvedObjectType accessingKlass, int cpi, boolean allowStickyFailures) {
        InterpreterResolvedObjectType type = super.resolvedTypeAt(accessingKlass, cpi, allowStickyFailures);
        if (resolutionListener != null) {
            resolutionListener.accept(type);
        }
        return type;
    }

    private static final ThreadLocal<Object[]> LAST_COMPILER_INDY_LINK = new ThreadLocal<>();

    @Override
    public JavaField lookupField(int cpi, ResolvedJavaMethod method, int opcode) {
        JavaField field = super.lookupField(cpi, method, opcode);
        if (field == null && tagAt(cpi) == ConstantPool.Tag.FIELD_REF) {
            return new UnresolvedJavaField(lookupType(memberClassIndex(cpi), opcode), fieldName(cpi).toString(), UnresolvedJavaType.create(fieldType(cpi).toString()));
        }
        return field;
    }

    @Override
    public JavaMethod lookupMethod(int cpi, int opcode) {
        JavaMethod method = super.lookupMethod(cpi, opcode);
        if (method == null && (tagAt(cpi) == ConstantPool.Tag.METHOD_REF || tagAt(cpi) == ConstantPool.Tag.INTERFACE_METHOD_REF)) {
            return new UnresolvedJavaMethod(methodName(cpi).toString(), CremaMethodAccess.toJVMCI(methodSignature(cpi), SymbolsSupport.getTypes()),
                            lookupType(memberClassIndex(cpi), opcode));
        }
        return method;
    }

    private static JavaMethod linkedTarget(JavaMethod method) {
        return method instanceof InterpreterResolvedInvokeGenericJavaMethod generic ? generic.getInvoker() : method;
    }

    @Override
    public JavaType lookupType(int cpi, int opcode) {
        Object entry = peekCachedEntry(cpi);
        if ((entry == null || entry instanceof StickyConstantError) && tagAt(cpi) == ConstantPool.Tag.CLASS) {
            return UnresolvedJavaType.create(SymbolsSupport.getTypes().fromClassNameEntry(className(cpi)).toString());
        }
        return super.lookupType(cpi, opcode);
    }

    @Override
    public Object lookupConstant(int cpi, boolean resolve) {
        if (tagAt(cpi) == ConstantPool.Tag.CLASS) {
            /* A class that is not loaded, or failed to load, is reported as an unresolved type. */
            return lookupType(cpi, Bytecodes.LDC);
        }
        return super.lookupConstant(cpi, resolve);
    }

    @Override
    public JavaMethod lookupMethod(int cpi, int opcode, ResolvedJavaMethod caller) {
        if (opcode == Bytecodes.INVOKEDYNAMIC) {
            LAST_COMPILER_INDY_LINK.remove();
            SuccessfulCallSiteLink link = linkInvokeDynamicForCompiler(cpi, caller);
            LAST_COMPILER_INDY_LINK.set(link == null ? null : new Object[]{cpi, link});
            return link == null ? null : link.getInvoker();
        }
        return linkedTarget(super.lookupMethod(cpi, opcode, caller));
    }

    @Override
    public JavaConstant lookupAppendix(int cpi, int opcode) {
        if (opcode == Bytecodes.INVOKEDYNAMIC) {
            Object[] last = LAST_COMPILER_INDY_LINK.get();
            if (last != null && (int) last[0] == cpi) {
                Object appendix = ((SuccessfulCallSiteLink) last[1]).getUnboxedAppendix();
                return appendix == null ? null : SubstrateObjectConstant.forObject(appendix);
            }
            return null;
        }
        if (opcode == Bytecodes.INVOKEVIRTUAL && peekCachedEntry(cpi) instanceof InterpreterResolvedInvokeGenericJavaMethod generic) {
            return generic.getAppendix() == null ? null : SubstrateObjectConstant.forObject(generic.getAppendix());
        }
        return super.lookupAppendix(cpi, opcode);
    }

    private SuccessfulCallSiteLink linkInvokeDynamicForCompiler(int rawIndex, ResolvedJavaMethod caller) {
        int indyCpi = rawIndex >>> 16;
        int encodedBci = rawIndex & 0xFFFF;
        if (indyCpi == 0 || encodedBci == 0 || !(caller instanceof InterpreterResolvedJavaMethod method)) {
            return null;
        }
        int bci = encodedBci - 1;
        Object entry = resolvedAt(indyCpi, getHolder(), false);
        if (!(entry instanceof ResolvedInvokeDynamicConstant constant)) {
            return null;
        }
        CallSiteLink link = constant.getCallSiteLink(method, bci);
        if (link == null) {
            link = constant.getCallSiteLink(constant.link(this, getHolder().getJavaClass(), method, bci));
        }
        if (link instanceof FailedCallSiteLink failed && failed.getFailure() instanceof LinkageError failure) {
            throw failure;
        }
        return link instanceof SuccessfulCallSiteLink successful ? successful : null;
    }

    @Override
    protected Object resolve(int cpi, InterpreterResolvedObjectType accessingClass) {
        ConstantPool.Tag tag = tagAt(cpi);
        return switch (tag) {
            case STRING -> resolveStringConstant(cpi, accessingClass);
            case FIELD_REF -> resolveFieldRefConstant(cpi, accessingClass);
            case INTERFACE_METHOD_REF -> resolveInterfaceMethodRefConstant(cpi, accessingClass);
            case METHOD_REF -> resolveClassMethodRefConstant(cpi, accessingClass);
            case CLASS -> resolveClassConstant(cpi, accessingClass);
            case METHODTYPE -> resolveMethodType(cpi, accessingClass);
            case METHODHANDLE -> resolveMethodHandle(cpi, accessingClass);
            case INVOKEDYNAMIC -> resolveInvokeDynamic(cpi, accessingClass);
            case DYNAMIC -> resolveDynamicConstant(cpi, accessingClass);
            default -> throw VMError.unimplemented("Unimplemented CP resolution for " + tag);
        };
    }

    private BootstrapMethodsAttribute bootstrapMethods(InterpreterResolvedObjectType accessingClass) {
        return classFileBootstrapMethods != null ? classFileBootstrapMethods : ((CremaResolvedObjectType) accessingClass).getBootstrapMethodsAttribute();
    }

    private Object resolveDynamicConstant(int cpi, InterpreterResolvedObjectType accessingType) {
        BootstrapMethodsAttribute bms = bootstrapMethods(accessingType);
        try {
            try {
                int bootstrapMethodIndex = dynamicBootstrapMethodAttrIndex(cpi);
                BootstrapMethodsAttribute.Entry boostrapEntry = bms.at(bootstrapMethodIndex);
                MethodHandle bootstrapmethodMethodHandle = resolvedMethodHandleAt(boostrapEntry.getBootstrapMethodRef(), accessingType);
                Object[] staticArguments = getStaticArguments(boostrapEntry, accessingType);
                Symbol<Name> nameSymbol = dynamicName(cpi);
                Symbol<Type> typeSymbol = dynamicType(cpi);
                Class<?> type = resolveSymbolAndAccessCheck(typeSymbol, accessingType).getJavaClass();
                Object result = Target_java_lang_invoke_MethodHandleNatives.linkDynamicConstant(
                                accessingType.getJavaClass(),
                                bootstrapmethodMethodHandle,
                                nameSymbol.toString(),
                                type,
                                staticArguments);
                JavaKind kind = TypeSymbols.getJavaKind(typeSymbol);
                if (kind.isObject()) {
                    if (result == null) {
                        return NULL_DYNAMIC_CONSTANT_SENTINEL;
                    }
                    return result;
                }
                if (kind.isPrimitive()) {
                    if (result == null) {
                        throw new InternalError("Null result instead of box");
                    }
                    if (!kind.toBoxedJavaClass().isInstance(result)) {
                        throw new InternalError("Primitive is not properly boxed");
                    }
                    return result;
                }
                throw new InternalError("Can only handle references and primitives");
            } catch (Error e) {
                throw e;
            } catch (Throwable e) {
                throw new BootstrapMethodError(e);
            }
        } catch (LinkageError e) {
            /*
             * Only save LinkageErrors in the constant pool. This is in line with HotSpot behaviour.
             * Needs clarification to section 5.4.3 of the VM spec (see JDK-6308271).
             */
            return new StickyConstantError(e);
        }
    }

    @Override
    public jdk.vm.ci.meta.ConstantPool.BootstrapMethodInvocation lookupBootstrapMethodInvocation(int index, int opcode, boolean resolve) {
        if (opcode != Bytecodes.INVOKEDYNAMIC) {
            return null;
        }
        int cpi = index >>> 16;
        if (cpi == 0 || tagAt(cpi) != ConstantPool.Tag.INVOKEDYNAMIC) {
            return null;
        }
        InterpreterResolvedObjectType accessingClass = getHolder();
        BootstrapMethodsAttribute.Entry entry = bootstrapMethods(accessingClass).at(invokeDynamicBootstrapMethodAttrIndex(cpi));
        int memberIndex = methodHandleMemberIndex(entry.getBootstrapMethodRef());
        ConstantPool.Tag memberTag = tagAt(memberIndex);
        ResolvedJavaMethod bootstrapMethod = memberTag == ConstantPool.Tag.METHOD_REF || memberTag == ConstantPool.Tag.INTERFACE_METHOD_REF ? resolvedMethodAt(accessingClass, memberIndex) : null;
        MethodType type = signatureToMethodType(SymbolsSupport.getSignatures().parsed(invokeDynamicSignature(cpi)), accessingClass);
        List<JavaConstant> staticArguments = new java.util.ArrayList<>(entry.numBootstrapArguments());
        for (int i = 0; i < entry.numBootstrapArguments(); i++) {
            char argIndex = entry.argAt(i);
            if (tagAt(argIndex) == ConstantPool.Tag.DYNAMIC) {
                staticArguments.add(JavaConstant.forInt(argIndex));
            } else {
                Object arg = switch (tagAt(argIndex)) {
                    case METHODHANDLE -> resolvedMethodHandleAt(argIndex, accessingClass);
                    case METHODTYPE -> resolvedMethodTypeAt(argIndex, accessingClass);
                    case CLASS -> resolvedTypeAt(accessingClass, argIndex).getJavaClass();
                    case STRING -> resolveStringAt(argIndex);
                    case INTEGER -> intAt(argIndex);
                    case LONG -> longAt(argIndex);
                    case DOUBLE -> doubleAt(argIndex);
                    case FLOAT -> floatAt(argIndex);
                    default -> throw VMError.unimplemented("Unimplemented bootstrap argument " + tagAt(argIndex));
                };
                staticArguments.add(SubstrateObjectConstant.forObject(arg));
            }
        }
        return new IndyBootstrapMethodInvocation(bootstrapMethod, entry.getBootstrapMethodRef(), invokeDynamicName(cpi).toString(), SubstrateObjectConstant.forObject(type),
                        List.copyOf(staticArguments));
    }

    private record IndyBootstrapMethodInvocation(ResolvedJavaMethod getMethod, int getMethodHandleIndex, String getName, JavaConstant getType, List<JavaConstant> getStaticArguments)
                    implements jdk.vm.ci.meta.ConstantPool.BootstrapMethodInvocation {
        @Override
        public boolean isInvokeDynamic() {
            return true;
        }

        @Override
        public void resolve() {
            throw VMError.intentionallyUnimplemented();
        }

        @Override
        public JavaConstant lookup() {
            return null;
        }
    }

    private Object resolveInvokeDynamic(int cpi, InterpreterResolvedObjectType accessingClass) {
        BootstrapMethodsAttribute bms = bootstrapMethods(accessingClass);
        int bootstrapMethodAttrIndex = this.invokeDynamicBootstrapMethodAttrIndex(cpi);
        BootstrapMethodsAttribute.Entry bsEntry = bms.at(bootstrapMethodAttrIndex);

        Symbol<Signature> invokeSignature = this.invokeDynamicSignature(cpi);
        Symbol<Type>[] parsedInvokeSignature = SymbolsSupport.getSignatures().parsed(invokeSignature);

        return new ResolvedInvokeDynamicConstant(bsEntry, parsedInvokeSignature, this.invokeDynamicName(cpi));
    }

    private Object resolveMethodHandle(int cpi, InterpreterResolvedObjectType accessingClass) {
        Object mtype;
        InterpreterResolvedJavaType mklass;
        Symbol<Name> refName;

        int memberIndex = this.methodHandleMemberIndex(cpi);

        ConstantPool.Tag refTag = this.tagAt(memberIndex);
        if (refTag == ConstantPool.Tag.METHOD_REF || refTag == ConstantPool.Tag.INTERFACE_METHOD_REF) {
            InterpreterResolvedJavaMethod target = this.resolvedMethodAt(accessingClass, memberIndex);
            Symbol<Type>[] parsed = target.getParsedSymbolicSignature(CremaRuntimeAccess.getInstance().getSymbolPool());

            mtype = signatureToMethodType(parsed, accessingClass);
            /*
             * we should use the klass from the method ref here rather than the declaring klass of
             * the target this is because the resolved target might come from a default method and
             * have an interface as declaring klass however if the refKind is invokeVirtual, it
             * would be illegal to use the interface type
             */
            int holderIndex = this.memberClassIndex(memberIndex);
            mklass = this.resolvedTypeAt(accessingClass, holderIndex);
            refName = target.getSymbolicName();
        } else {
            assert refTag == ConstantPool.Tag.FIELD_REF;
            InterpreterResolvedJavaField field = this.resolvedFieldAt(accessingClass, memberIndex);
            mtype = field.getResolvedType().getJavaClass();
            mklass = field.getDeclaringClass();
            refName = field.getSymbolicName();
        }
        String mname = refName.toString();
        int refKind = this.methodHandleRefKind(cpi);
        return Target_java_lang_invoke_MethodHandleNatives.linkMethodHandleConstant(
                        accessingClass.getJavaClass(), refKind,
                        mklass.getJavaClass(), mname, mtype);
    }

    private Object resolveMethodType(int cpi, InterpreterResolvedObjectType accessingClass) {
        Symbol<Signature> sig = this.methodTypeSignature(cpi);
        Symbol<Type>[] parsed = SymbolsSupport.getSignatures().parsed(sig);
        return signatureToMethodType(parsed, accessingClass);
    }

    private String resolveStringConstant(int stringIndex, @SuppressWarnings("unused") InterpreterResolvedObjectType accessingKlass) {
        int utf8Index = this.stringUtf8Index(stringIndex);
        String string = this.utf8At(utf8Index).toString().intern(); // intern?
        return string;
    }

    private static InterpreterResolvedJavaType resolveSymbolOrThrow(Symbol<Type> type, InterpreterResolvedObjectType accessingClass) {
        DynamicHub hub = DynamicHub.fromClass(CremaSupport.singleton().resolveOrThrow(type, accessingClass));
        return (InterpreterResolvedJavaType) DynamicHubUtils.getInterpreterType(hub);
    }

    private Object resolveClassConstant(int classIndex, InterpreterResolvedObjectType accessingKlass) {
        assert accessingKlass != null;
        assert tagAt(classIndex) == ConstantPool.Tag.CLASS;

        Object entry = this.cachedEntries[classIndex];
        Symbol<Type> type = null;

        boolean allowArbitraryClassLoading;
        if (entry == null) {
            // CP comes from dynamically loaded .class file.
            Symbol<Name> className = this.className(classIndex);
            type = SymbolsSupport.getTypes().fromClassNameEntry(className);
            allowArbitraryClassLoading = true;
        } else if (entry instanceof UnresolvedJavaType unresolvedJavaType) {
            // CP comes from build-time JVMCI type, derive type from UnresolvedJavaType.
            type = SymbolsSupport.getTypes().getOrCreateValidType(unresolvedJavaType.getName());
            allowArbitraryClassLoading = false;
        } else if (entry instanceof InterpreterResolvedJavaType resolved) {
            // concurrent resolution
            return resolved;
        } else if (entry instanceof StickyConstantError resolved) {
            // concurrent resolution
            return resolved;
        } else {
            throw VMError.shouldNotReachHere("Invalid cached CP entry, expected unresolved type, but got " + entry);
        }

        assert type != null;

        try (var _ = ClassLoading.allowArbitraryClassLoading(allowArbitraryClassLoading)) {
            /*- GR-73965: Access Checks */
            return resolveSymbolAndAccessCheck(type, accessingKlass);
        } catch (LinkageError e) {
            // Comment from Hotspot:
            // Just throw the exception and don't prevent these classes from being loaded for
            // virtual machine errors like StackOverflow and OutOfMemoryError, etc.
            // Needs clarification to section 5.4.3 of the JVM spec (see 6308271)
            return new StickyConstantError(e);
        }
    }

    private InterpreterResolvedJavaField resolveFieldRefConstant(int fieldIndex, InterpreterResolvedObjectType accessingClass) {
        assert accessingClass != null;
        assert tagAt(fieldIndex) == ConstantPool.Tag.FIELD_REF;

        Object entry = this.cachedEntries[fieldIndex];

        Symbol<Name> fieldName = null;
        Symbol<Type> fieldType = null;
        InterpreterResolvedJavaType holder = null;

        if (entry == null) {
            // CP comes from dynamically loaded .class file.
            fieldName = this.fieldName(fieldIndex);
            fieldType = this.fieldType(fieldIndex);
            int memberClassIndex = this.memberClassIndex(fieldIndex);
            holder = resolvedTypeAt(accessingClass, memberClassIndex);
        } else if (entry instanceof UnresolvedJavaField unresolvedJavaField) {
            Throwable cause = unresolvedJavaField.getCause();
            if (cause != null) {
                throw uncheckedThrow(cause);
            }
            // CP comes from build-time JVMCI type, derive it from UnresolvedJavaField.
            fieldName = SymbolsSupport.getNames().getOrCreate(unresolvedJavaField.getName());
            fieldType = SymbolsSupport.getTypes().getOrCreateValidType(unresolvedJavaField.getType().getName());
            Symbol<Type> holderType = SymbolsSupport.getTypes().getOrCreateValidType(unresolvedJavaField.getDeclaringClass().getName());
            assert !TypeSymbols.isPrimitive(holderType) && !TypeSymbols.isArray(holderType);
            // Perf. note: The holder is re-resolved every-time (never cached).
            holder = resolveSymbolAndAccessCheck(holderType, accessingClass);
        } else if (entry instanceof InterpreterResolvedJavaField resolved) {
            // concurrent resolution
            return resolved;
        } else {
            throw VMError.shouldNotReachHere("Invalid cached CP entry, expected unresolved field, but got " + entry);
        }

        InterpreterResolvedJavaField result = CremaLinkResolver.resolveFieldSymbolOrThrow(CremaRuntimeAccess.getInstance(), accessingClass, fieldName, fieldType, holder, true, true);
        return result;
    }

    private Object resolveClassMethodRefConstant(int methodIndex, InterpreterResolvedObjectType accessingClass) {
        assert accessingClass != null;
        assert this.tagAt(methodIndex) == ConstantPool.Tag.METHOD_REF;

        Object entry = this.peekCachedEntry(methodIndex);

        Symbol<Name> methodName = null;
        Symbol<Signature> methodSignature = null;
        InterpreterResolvedJavaType holder = null;

        if (entry == null) {
            // CP comes from a dynamically loaded .class file.
            methodName = this.methodName(methodIndex);
            methodSignature = this.methodSignature(methodIndex);
            int memberClassIndex = this.memberClassIndex(methodIndex);
            holder = this.resolvedTypeAt(accessingClass, memberClassIndex);
        } else if (entry instanceof UnresolvedJavaMethod unresolvedJavaMethod) {
            Throwable cause = unresolvedJavaMethod.getCause();
            if (cause != null) {
                throw uncheckedThrow(cause);
            }
            // CP comes from build-time JVMCI type, derive it from UnresolvedJavaMethod.
            methodName = SymbolsSupport.getNames().getOrCreate(unresolvedJavaMethod.getName());
            methodSignature = SymbolsSupport.getSignatures().getOrCreateValidSignature(unresolvedJavaMethod.getSignature().toMethodDescriptor());
            Symbol<Type> holderType = SymbolsSupport.getTypes().getOrCreateValidType(unresolvedJavaMethod.getDeclaringClass().getName());
            // Perf. note: The holder is re-resolved every-time (never cached).
            holder = resolveSymbolAndAccessCheck(holderType, accessingClass);
        } else if (entry instanceof InterpreterResolvedJavaMethod resolved) {
            // concurrent resolution
            return resolved;
        } else if (entry instanceof LinkedInvokeCacheEntry resolved) {
            // concurrent resolution
            return resolved;
        } else {
            throw VMError.shouldNotReachHere("Invalid cached CP entry, expected unresolved method, but got " + entry);
        }

        InterpreterResolvedJavaMethod classMethod = CremaLinkResolver.resolveMethodSymbol(CremaRuntimeAccess.getInstance(), accessingClass, methodName, methodSignature, holder, false,
                        true, true);

        if (classMethod.getSignaturePolymorphicIntrinsic() == SignaturePolymorphicIntrinsic.InvokeGeneric && classMethod.isNative()) {
            return InterpreterResolvedInvokeGenericJavaMethod.linkInvokeGeneric(classMethod, accessingClass);
        }

        return classMethod;
    }

    private Object resolveInterfaceMethodRefConstant(int interfaceMethodIndex, InterpreterResolvedObjectType accessingClass) {
        assert tagAt(interfaceMethodIndex) == ConstantPool.Tag.INTERFACE_METHOD_REF;

        Object entry = this.cachedEntries[interfaceMethodIndex];

        Symbol<Name> methodName = null;
        Symbol<Signature> methodSignature = null;
        InterpreterResolvedJavaType holder = null;

        if (entry == null) {
            // CP comes from dynamically loaded .class file.
            methodName = this.methodName(interfaceMethodIndex);
            methodSignature = this.methodSignature(interfaceMethodIndex);
            int memberClassIndex = this.memberClassIndex(interfaceMethodIndex);
            holder = resolvedTypeAt(accessingClass, memberClassIndex);
        } else if (entry instanceof UnresolvedJavaMethod unresolvedJavaMethod) {
            Throwable cause = unresolvedJavaMethod.getCause();
            if (cause != null) {
                throw uncheckedThrow(cause);
            }
            // CP comes from build-time JVMCI type, derive it from UnresolvedJavaMethod.
            methodName = SymbolsSupport.getNames().getOrCreate(unresolvedJavaMethod.getName());
            methodSignature = SymbolsSupport.getSignatures().getOrCreateValidSignature(unresolvedJavaMethod.getSignature().toMethodDescriptor());
            Symbol<Type> holderType = SymbolsSupport.getTypes().getOrCreateValidType(unresolvedJavaMethod.getDeclaringClass().getName());
            // Perf. note: The holder is re-resolved every-time (never cached).
            holder = resolveSymbolAndAccessCheck(holderType, accessingClass);
        } else if (entry instanceof InterpreterResolvedJavaMethod resolved) {
            // concurrent resolution
            return resolved;
        } else if (entry instanceof LinkedInvokeCacheEntry resolved) {
            // concurrent resolution
            return resolved;
        } else {
            throw VMError.shouldNotReachHere("Invalid cached CP entry, expected unresolved method, but got " + entry);
        }

        return CremaLinkResolver.resolveMethodSymbol(CremaRuntimeAccess.getInstance(), accessingClass, methodName, methodSignature, holder, true,
                        true, true);
    }

    public Object[] getStaticArguments(BootstrapMethodsAttribute.Entry entry, InterpreterResolvedObjectType accessingClass) {
        Object[] args = new Object[entry.numBootstrapArguments()];
        for (int i = 0; i < entry.numBootstrapArguments(); i++) {
            args[i] = switch (tagAt(entry.argAt(i))) {
                case METHODHANDLE -> this.resolvedMethodHandleAt(entry.argAt(i), accessingClass);
                case METHODTYPE -> this.resolvedMethodTypeAt(entry.argAt(i), accessingClass);
                case DYNAMIC -> this.resolvedDynamicConstantAt(entry.argAt(i), accessingClass);
                case CLASS -> this.resolvedTypeAt(accessingClass, entry.argAt(i)).getJavaClass();
                case STRING -> this.resolveStringAt(entry.argAt(i));
                case INTEGER -> this.intAt(entry.argAt(i));
                case LONG -> this.longAt(entry.argAt(i));
                case DOUBLE -> this.doubleAt(entry.argAt(i));
                case FLOAT -> this.floatAt(entry.argAt(i));
                default -> throw VMError.unimplemented("Unimplemented CP resolution for " + tagAt(entry.argAt(i)));
            };
        }
        return args;
    }

    public static MethodType signatureToMethodType(Symbol<Type>[] signature, InterpreterResolvedObjectType accessingClass) {
        Symbol<Type> rt = SignatureSymbols.returnType(signature);
        int pcount = SignatureSymbols.parameterCount(signature);
        Class<?>[] ptypes = new Class<?>[pcount];
        Class<?> rtype;
        for (int i = 0; i < pcount; i++) {
            Symbol<Type> paramType = SignatureSymbols.parameterType(signature, i);
            ptypes[i] = resolveSymbolAndAccessCheck(paramType, accessingClass).getJavaClass();
        }
        rtype = resolveSymbolAndAccessCheck(rt, accessingClass).getJavaClass();

        return Target_java_lang_invoke_MethodHandleNatives.findMethodHandleType(rtype, ptypes);
    }

    private static InterpreterResolvedJavaType resolveSymbolAndAccessCheck(Symbol<Type> type, InterpreterResolvedObjectType accessingClass) {
        try (var _ = ClassLoading.allowArbitraryClassLoading()) {
            InterpreterResolvedJavaType resolvedType = resolveSymbolOrThrow(type, accessingClass);
            AccessChecks.ensureTypeAccess(resolvedType, accessingClass);
            return resolvedType;
        }
    }

    @Override
    public String lookupUtf8(int cpi) {
        return utf8At(cpi).toString();
    }
}
