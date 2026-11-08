package tncrema;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;

import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.core.meta.SubstrateObjectConstant;
import com.oracle.svm.graal.RuntimeCompilationSupport;
import com.oracle.svm.interpreter.InterpreterToVM;
import com.oracle.svm.interpreter.metadata.CremaMethodAccess;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;

import jdk.graal.compiler.api.replacements.SnippetReflectionProvider;
import jdk.graal.compiler.phases.util.Providers;
import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.ConstantReflectionProvider;
import jdk.vm.ci.meta.DeoptimizationAction;
import jdk.vm.ci.meta.DeoptimizationReason;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.MemoryAccessProvider;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.MethodHandleAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaRecordComponent;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.meta.SpeculationLog.Speculation;

final class CremaProviders {

    static Providers create() {
        var runtimeConfig = RuntimeCompilationSupport.getRuntimeConfig();
        Providers base = runtimeConfig.getProviders();
        var codeCache = base.getCodeCache() != null ? base.getCodeCache() : runtimeConfig.getBackendForNormalMethod().getProviders().getCodeCache();
        CremaMetaAccess metaAccess = new CremaMetaAccess(base.getMetaAccess());
        CremaSnippetReflection snippetReflection = new CremaSnippetReflection(base.getSnippetReflection());
        CremaConstantReflection constantReflection = new CremaConstantReflection(base.getConstantReflection(), snippetReflection);
        return new Providers(metaAccess, codeCache, constantReflection, new CremaConstantFieldProvider(metaAccess), base.getForeignCalls(), base.getLowerer(), base.getReplacements(),
                        base.getStampProvider(), base.getPlatformConfigurationProvider(), base.getMetaAccessExtensionProvider(), snippetReflection, base.getWordTypes(),
                        base.getLoopsDataProvider());
    }

    static InterpreterResolvedJavaType typeOf(Class<?> clazz) {
        Object type = com.oracle.svm.core.hub.DynamicHubUtils.getInterpreterType(DynamicHub.fromClass(clazz));
        if (type == null) {
            throw new IllegalArgumentException("No Crema metadata for " + clazz + " (not preserved in the image?)");
        }
        return (InterpreterResolvedJavaType) type;
    }

    static Class<?> classOf(JavaType type, ResolvedJavaType accessingClass) {
        ResolvedJavaType resolved = type instanceof ResolvedJavaType r ? r : type.resolve(accessingClass);
        return ((InterpreterResolvedJavaType) resolved).getJavaClass();
    }

    static final class CremaConstantFieldProvider extends jdk.graal.compiler.core.common.spi.JavaConstantFieldProvider {
        CremaConstantFieldProvider(MetaAccessProvider metaAccess) {
            super(metaAccess);
        }
    }

    static final class CremaMetaAccess implements MetaAccessProvider {
        private final MetaAccessProvider base;

        CremaMetaAccess(MetaAccessProvider base) {
            this.base = base;
        }

        @Override
        public ResolvedJavaType lookupJavaType(Class<?> clazz) {
            return typeOf(clazz);
        }

        @Override
        public ResolvedJavaMethod lookupJavaMethod(Executable reflectionMethod) {
            return CremaMethodAccess.toJVMCI(reflectionMethod);
        }

        @Override
        public ResolvedJavaField lookupJavaField(Field reflectionField) {
            InterpreterResolvedJavaType type = typeOf(reflectionField.getDeclaringClass());
            ResolvedJavaField[] fields = Modifier.isStatic(reflectionField.getModifiers()) ? type.getStaticFields() : type.getInstanceFields(false);
            for (ResolvedJavaField field : fields) {
                if (field.getName().equals(reflectionField.getName())) {
                    return field;
                }
            }
            throw new IllegalArgumentException("No Crema metadata for field " + reflectionField);
        }

        @Override
        public ResolvedJavaRecordComponent lookupJavaRecordComponent(RecordComponent recordComponent) {
            InterpreterResolvedJavaType type = typeOf(recordComponent.getDeclaringRecord());
            for (ResolvedJavaRecordComponent component : type.getRecordComponents()) {
                if (component.getName().equals(recordComponent.getName())) {
                    return component;
                }
            }
            throw new IllegalArgumentException("No Crema metadata for record component " + recordComponent);
        }

        @Override
        public ResolvedJavaType lookupJavaType(JavaConstant constant) {
            if (!(constant instanceof SubstrateObjectConstant)) {
                return null;
            }
            return typeOf(SubstrateObjectConstant.asObject(constant).getClass());
        }

        @Override
        public long getMemorySize(JavaConstant constant) {
            return base.getMemorySize(constant);
        }

        @Override
        public Signature parseMethodDescriptor(String methodDescriptor) {
            var signature = com.oracle.svm.core.hub.registry.SymbolsSupport.getSignatures().getOrCreateValidSignature(methodDescriptor);
            if (signature == null) {
                throw new IllegalArgumentException("Invalid method descriptor: " + methodDescriptor);
            }
            return CremaMethodAccess.toJVMCI(signature, com.oracle.svm.core.hub.registry.SymbolsSupport.getTypes());
        }

        @Override
        public JavaConstant encodeDeoptActionAndReason(DeoptimizationAction action, DeoptimizationReason reason, int debugId) {
            return base.encodeDeoptActionAndReason(action, reason, debugId);
        }

        @Override
        public JavaConstant encodeSpeculation(Speculation speculation) {
            return base.encodeSpeculation(speculation);
        }

        @Override
        public Speculation decodeSpeculation(JavaConstant constant, jdk.vm.ci.meta.SpeculationLog speculationLog) {
            return base.decodeSpeculation(constant, speculationLog);
        }

        @Override
        public DeoptimizationReason decodeDeoptReason(JavaConstant constant) {
            return base.decodeDeoptReason(constant);
        }

        @Override
        public DeoptimizationAction decodeDeoptAction(JavaConstant constant) {
            return base.decodeDeoptAction(constant);
        }

        @Override
        public int decodeDebugId(JavaConstant constant) {
            return base.decodeDebugId(constant);
        }

        @Override
        public int getArrayBaseOffset(JavaKind elementKind) {
            return base.getArrayBaseOffset(elementKind);
        }

        @Override
        public int getArrayIndexScale(JavaKind elementKind) {
            return base.getArrayIndexScale(elementKind);
        }
    }

    static final class CremaSnippetReflection implements SnippetReflectionProvider {
        private final SnippetReflectionProvider base;

        CremaSnippetReflection(SnippetReflectionProvider base) {
            this.base = base;
        }

        @Override
        public JavaConstant forObject(Object object) {
            return base.forObject(object);
        }

        @Override
        public <T> T asObject(Class<T> type, JavaConstant constant) {
            return constant.isNull() || constant instanceof SubstrateObjectConstant ? base.asObject(type, constant) : null;
        }

        @Override
        public JavaConstant forBoxed(JavaKind kind, Object value) {
            return base.forBoxed(kind, value);
        }

        @Override
        public <T> T getInjectedNodeIntrinsicParameter(Class<T> type) {
            return base.getInjectedNodeIntrinsicParameter(type);
        }

        @Override
        public Class<?> originalClass(ResolvedJavaType type) {
            return type instanceof InterpreterResolvedJavaType t ? t.getJavaClass() : null;
        }

        @Override
        public Executable originalMethod(ResolvedJavaMethod method) {
            if (!(method instanceof InterpreterResolvedJavaMethod) || method.isClassInitializer()) {
                return null;
            }
            return originalMethods.computeIfAbsent(method, m -> java.util.Optional.ofNullable(findOriginalMethod(m))).orElse(null);
        }

        private final java.util.Map<ResolvedJavaMethod, java.util.Optional<Executable>> originalMethods = new java.util.concurrent.ConcurrentHashMap<>();

        private Executable findOriginalMethod(ResolvedJavaMethod method) {
            ResolvedJavaType holder = method.getDeclaringClass();
            Class<?> declaringClass = originalClass(holder);
            Signature signature = method.getSignature();
            Class<?>[] parameterTypes = new Class<?>[signature.getParameterCount(false)];
            for (int i = 0; i < parameterTypes.length; i++) {
                parameterTypes[i] = classOf(signature.getParameterType(i, holder), holder);
            }
            try {
                if (method.isConstructor()) {
                    return declaringClass.getDeclaredConstructor(parameterTypes);
                }
                Class<?> returnType = classOf(signature.getReturnType(holder), holder);
                for (java.lang.reflect.Method candidate : declaringClass.getDeclaredMethods()) {
                    if (candidate.getName().equals(method.getName()) && candidate.getReturnType() == returnType && java.util.Arrays.equals(candidate.getParameterTypes(), parameterTypes)) {
                        return candidate;
                    }
                }
                return null;
            } catch (NoSuchMethodException e) {
                return null;
            }
        }

        @Override
        public Field originalField(ResolvedJavaField field) {
            Class<?> declaringClass = originalClass(field.getDeclaringClass());
            try {
                return declaringClass == null ? null : declaringClass.getDeclaredField(field.getName());
            } catch (NoSuchFieldException e) {
                return null;
            }
        }
    }

    private static final java.util.Map<String, java.util.function.Supplier<Object>> REMOVED_STATIC_FIELD_VALUES = java.util.Map.ofEntries(
                    java.util.Map.entry("java.lang.System.props", System::getProperties),
                    java.util.Map.entry("jdk.internal.access.SharedSecrets.javaBeansAccess", CremaProviders::javaBeansAccess),
                    java.util.Map.entry("jdk.internal.access.SharedSecrets.javaAWTFontAccess", CremaProviders::javaAWTFontAccess),
                    java.util.Map.entry("jdk.internal.icu.text.BidiBase$TextAttributeConstants.jafa", CremaProviders::javaAWTFontAccess),
                    java.util.Map.entry("jdk.internal.icu.text.BidiBase$TextAttributeConstants.RUN_DIRECTION", () -> textAttribute("RUN_DIRECTION")),
                    java.util.Map.entry("jdk.internal.icu.text.BidiBase$TextAttributeConstants.NUMERIC_SHAPING", () -> textAttribute("NUMERIC_SHAPING")),
                    java.util.Map.entry("jdk.internal.icu.text.BidiBase$TextAttributeConstants.BIDI_EMBEDDING", () -> textAttribute("BIDI_EMBEDDING")),
                    java.util.Map.entry("jdk.internal.icu.text.BidiBase$NumericShapings.jafa", CremaProviders::javaAWTFontAccess));

    private static void initializeDesktopClass(String name) {
        try {
            Class.forName(name.replace(',', '.'), true, null);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Class of java.desktop not found", e);
        }
    }

    private static Object javaBeansAccess() {
        initializeDesktopClass("java,beans,Introspector");
        return java.util.Objects.requireNonNull(jdk.internal.access.SharedSecrets.getJavaBeansAccess());
    }

    private static jdk.internal.access.JavaAWTFontAccess javaAWTFontAccess() {
        initializeDesktopClass("java,awt,font,TextAttribute");
        initializeDesktopClass("java,awt,font,NumericShaper");
        return java.util.Objects.requireNonNull(jdk.internal.access.SharedSecrets.getJavaAWTFontAccess());
    }

    private static Object textAttribute(String name) {
        return javaAWTFontAccess().getTextAttributeConstant(name);
    }

    static java.util.function.Supplier<Object> removedStaticFieldValue(ResolvedJavaField field) {
        return REMOVED_STATIC_FIELD_VALUES.get(field.getDeclaringClass().toJavaName() + "." + field.getName());
    }

    static final class CremaConstantReflection implements ConstantReflectionProvider {
        private final ConstantReflectionProvider base;
        private final SnippetReflectionProvider snippetReflection;

        CremaConstantReflection(ConstantReflectionProvider base, SnippetReflectionProvider snippetReflection) {
            this.base = base;
            this.snippetReflection = snippetReflection;
        }

        @Override
        public JavaConstant readFieldValue(ResolvedJavaField field, JavaConstant receiver) {
            JavaConstant result = readFieldValue0(field, receiver);
            if (result == null && REPORT_MISSING_VALUES && MISSING_VALUES.add(field)) {
                System.err.println("tncrema: no value for " + field.format("%H.%n %T") + (receiver == null ? "" : " of " + receiver));
            }
            return result;
        }

        private static final boolean REPORT_MISSING_VALUES = Boolean.getBoolean("tncrema.missingvalues");
        private static final java.util.Set<ResolvedJavaField> MISSING_VALUES = java.util.concurrent.ConcurrentHashMap.newKeySet();

        private static JavaConstant removedStaticConstant(InterpreterResolvedJavaField iField) {
            if (!iField.isStatic() || !iField.isFinal()) {
                return null;
            }
            if (iField.isSynthetic() && iField.getName().equals("$assertionsDisabled")) {
                Class<?> holder = iField.getDeclaringClass().getJavaClass();
                return holder == null ? null : JavaConstant.forBoolean(!holder.desiredAssertionStatus());
            }
            if (iField.isSynthetic() && iField.getName().startsWith("$SwitchMap$")) {
                int[] switchMap = Main.CLASS_FILES.switchMap(iField);
                return switchMap == null ? null : SubstrateObjectConstant.forObject(switchMap);
            }
            if ((iField.getModifiers() & 0x4000) != 0) {
                Class<?> holder = iField.getDeclaringClass().getJavaClass();
                Object[] constants = holder == null ? null : holder.getEnumConstants();
                if (constants != null) {
                    for (Object c : constants) {
                        if (((Enum<?>) c).name().equals(iField.getName())) {
                            return SubstrateObjectConstant.forObject(c);
                        }
                    }
                }
                return null;
            }
            return iField.getConstantValue();
        }

        private JavaConstant readFieldValue0(ResolvedJavaField field, JavaConstant receiver) {
            if (!(field instanceof InterpreterResolvedJavaField iField)) {
                return base.readFieldValue(field, receiver);
            }
            if (iField.isStatic()) {
                java.util.function.Supplier<Object> value = removedStaticFieldValue(iField);
                if (value != null) {
                    return SubstrateObjectConstant.forObject(value.get());
                }
            }
            if (receiver instanceof SubstrateObjectConstant && iField.getName().equals("inlineObjects") &&
                            SubstrateObjectConstant.asObject(receiver) instanceof jdk.vm.ci.code.TargetDescription target) {
                return JavaConstant.forBoolean(target.inlineObjects);
            }
            if (iField.isUndefined()) {
                return removedStaticConstant(iField);
            }
            if (iField.isUnmaterializedConstant()) {
                JavaConstant folded = iField.getUnmaterializedConstant();
                if (folded instanceof com.oracle.svm.interpreter.metadata.ReferenceConstant<?> ref) {
                    Object referent = ref.getReferent();
                    return referent == null ? JavaConstant.NULL_POINTER : SubstrateObjectConstant.forObject(referent);
                }
                return folded == null || folded.getJavaKind() == jdk.vm.ci.meta.JavaKind.Illegal ? removedStaticConstant(iField) : folded;
            }
            if (iField.getOffset() < 0) {
                return removedStaticConstant(iField);
            }
            if (iField.isWordStorage()) {
                return null;
            }
            Object baseObject;
            if (iField.isStatic()) {
                InterpreterResolvedJavaType declaringClass = iField.getDeclaringClass();
                if (!declaringClass.isInitialized()) {
                    return null;
                }
                baseObject = ((InterpreterResolvedObjectType) declaringClass).getStaticStorage(iField.getJavaKind().isPrimitive(), iField.getInstalledLayerNum());
            } else {
                if (!(receiver instanceof SubstrateObjectConstant)) {
                    return null;
                }
                baseObject = SubstrateObjectConstant.asObject(receiver);
                if (!iField.getDeclaringClass().getJavaClass().isInstance(baseObject)) {
                    return null;
                }
            }
            return switch (iField.getJavaKind()) {
                case Boolean -> JavaConstant.forBoolean(InterpreterToVM.getFieldBoolean(baseObject, iField));
                case Byte -> JavaConstant.forByte(InterpreterToVM.getFieldByte(baseObject, iField));
                case Short -> JavaConstant.forShort(InterpreterToVM.getFieldShort(baseObject, iField));
                case Char -> JavaConstant.forChar(InterpreterToVM.getFieldChar(baseObject, iField));
                case Int -> JavaConstant.forInt(InterpreterToVM.getFieldInt(baseObject, iField));
                case Long -> JavaConstant.forLong(InterpreterToVM.getFieldLong(baseObject, iField));
                case Float -> JavaConstant.forFloat(InterpreterToVM.getFieldFloat(baseObject, iField));
                case Double -> JavaConstant.forDouble(InterpreterToVM.getFieldDouble(baseObject, iField));
                case Object -> snippetReflection.forObject(InterpreterToVM.getFieldObject(baseObject, iField));
                default -> throw new IllegalArgumentException("Unexpected field kind " + iField.getJavaKind());
            };
        }

        @Override
        public ResolvedJavaType asJavaType(Constant constant) {
            if (constant instanceof SubstrateObjectConstant javaConstant && SubstrateObjectConstant.asObject(javaConstant) instanceof Class<?> clazz) {
                return typeOf(clazz);
            }
            return null;
        }

        @Override
        public JavaConstant asJavaClass(ResolvedJavaType type) {
            return snippetReflection.forObject(((InterpreterResolvedJavaType) type).getJavaClass());
        }

        @Override
        public Constant asObjectHub(ResolvedJavaType type) {
            return type instanceof InterpreterResolvedJavaType ? asJavaClass(type) : base.asObjectHub(type);
        }

        @Override
        public Boolean constantEquals(Constant x, Constant y) {
            return base.constantEquals(x, y);
        }

        @Override
        public Integer readArrayLength(JavaConstant array) {
            return base.readArrayLength(array);
        }

        @Override
        public JavaConstant readArrayElement(JavaConstant array, int index) {
            return base.readArrayElement(array, index);
        }

        @Override
        public JavaConstant boxPrimitive(JavaConstant source) {
            return base.boxPrimitive(source);
        }

        @Override
        public JavaConstant unboxPrimitive(JavaConstant source) {
            return base.unboxPrimitive(source);
        }

        @Override
        public JavaConstant forString(String value) {
            return base.forString(value);
        }

        @Override
        public MethodHandleAccessProvider getMethodHandleAccess() {
            return CremaMethodHandleAccess.INSTANCE;
        }

        @Override
        public MemoryAccessProvider getMemoryAccessProvider() {
            return base.getMemoryAccessProvider();
        }

        @Override
        public int identityHashCode(JavaConstant constant) {
            return base.identityHashCode(constant);
        }

        @Override
        public int makeIdentityHashCode(JavaConstant constant, int requestedValue) {
            return base.makeIdentityHashCode(constant, requestedValue);
        }
    }

    static final class CremaMethodHandleAccess implements MethodHandleAccessProvider {
        static final CremaMethodHandleAccess INSTANCE = new CremaMethodHandleAccess();

        @Override
        public IntrinsicMethod lookupMethodHandleIntrinsic(ResolvedJavaMethod method) {
            if (!method.isNative() || !"Ljava/lang/invoke/MethodHandle;".equals(method.getDeclaringClass().getName())) {
                return null;
            }
            return switch (method.getName()) {
                case "invokeBasic" -> IntrinsicMethod.INVOKE_BASIC;
                case "linkToStatic" -> IntrinsicMethod.LINK_TO_STATIC;
                case "linkToSpecial" -> IntrinsicMethod.LINK_TO_SPECIAL;
                case "linkToVirtual" -> IntrinsicMethod.LINK_TO_VIRTUAL;
                case "linkToInterface" -> IntrinsicMethod.LINK_TO_INTERFACE;
                case "linkToNative" -> IntrinsicMethod.LINK_TO_NATIVE;
                default -> null;
            };
        }

        @Override
        public ResolvedJavaMethod resolveInvokeBasicTarget(JavaConstant methodHandle, boolean forceBytecodeGeneration) {
            if (methodHandle instanceof SubstrateObjectConstant && SubstrateObjectConstant.asObject(methodHandle) instanceof java.lang.invoke.MethodHandle handle) {
                var entry = forceBytecodeGeneration ? com.oracle.svm.core.methodhandles.MethodHandleInterpreterUtils.extractVMEntry(handle)
                                : com.oracle.svm.core.methodhandles.MethodHandleInterpreterUtils.peekVMEntry(handle);
                return entry == null ? null : InterpreterResolvedJavaMethod.fromMemberName(entry);
            }
            return null;
        }

        @Override
        public ResolvedJavaMethod resolveLinkToTarget(JavaConstant memberName) {
            if (memberName instanceof SubstrateObjectConstant && SubstrateObjectConstant.asObject(memberName) instanceof com.oracle.svm.core.invoke.Target_java_lang_invoke_MemberName target) {
                return InterpreterResolvedJavaMethod.fromMemberName(target);
            }
            return null;
        }
    }
}
