package tncrema;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;

import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;

import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.MetaAccessProvider;
import jdk.vm.ci.meta.ResolvedJavaField;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import tn.jdk.graal.compiler.hostvmaccess.HostVMAccessBuilder;
import tn.jdk.graal.compiler.phases.util.Providers;

final class CremaNativeHost implements HostVMAccessBuilder.NativeHost {

    @Override
    public Providers createProviders(ClassLoader appClassLoader) {
        jdk.graal.compiler.phases.util.Providers crema = CremaProviders.create();
        Main.CLASS_FILES.setSnippetReflection(crema.getSnippetReflection());
        MetaAccessProvider metaAccess = crema.getMetaAccess();
        return new Providers(metaAccess, crema.getCodeCache(), crema.getConstantReflection(),
                        new tn.jdk.graal.compiler.core.common.spi.JavaConstantFieldProvider(metaAccess) {
                        },
                        null, new HostLowering(crema.getLowerer()), null,
                        new tn.jdk.graal.compiler.nodes.spi.StampProvider() {
                            private final tn.jdk.graal.compiler.core.common.type.AbstractPointerStamp hub = tn.jdk.graal.compiler.core.common.type.StampFactory.objectNonNull(
                                            tn.jdk.graal.compiler.core.common.type.TypeReference.createExactTrusted(metaAccess.lookupJavaType(Class.class)));

                            @Override
                            public tn.jdk.graal.compiler.core.common.type.AbstractPointerStamp createHubStamp(tn.jdk.graal.compiler.core.common.type.ObjectStamp object) {
                                return hub;
                            }

                            @Override
                            public tn.jdk.graal.compiler.core.common.type.AbstractPointerStamp createMethodStamp() {
                                return tn.com.oracle.svm.core.meta.SubstrateMethodRefStamp.pointerNonNull();
                            }

                            @Override
                            public tn.jdk.graal.compiler.core.common.type.AbstractPointerStamp createMethodAlwaysNullStamp() {
                                return tn.com.oracle.svm.core.meta.SubstrateMethodRefStamp.pointerAlwaysNull();
                            }

                            @Override
                            public jdk.vm.ci.meta.Constant methodPointerAlwaysNullConstant() {
                                return JavaConstant.NULL_POINTER;
                            }
                        },
                        null,
                        new MetaAccessExtension(),
                        new SnippetReflection(crema.getSnippetReflection()),
                        new tn.jdk.graal.compiler.word.WordTypes(metaAccess, JavaKind.Long),
                        new tn.jdk.graal.compiler.nodes.loop.LoopsDataProviderImpl());
    }

    @Override
    public boolean owns(Object jvmciObject) {
        return jvmciObject instanceof InterpreterResolvedJavaType || jvmciObject instanceof InterpreterResolvedJavaMethod || jvmciObject instanceof InterpreterResolvedJavaField;
    }

    @Override
    public ClassLoader guestParentClassLoader() {
        return tn.com.oracle.svm.hosted.NativeImageSystemClassLoader.singleton();
    }

    static final class SnippetReflection implements tn.jdk.graal.compiler.api.replacements.SnippetReflectionProvider {
        private final jdk.graal.compiler.api.replacements.SnippetReflectionProvider base;

        SnippetReflection(jdk.graal.compiler.api.replacements.SnippetReflectionProvider base) {
            this.base = base;
        }

        @Override
        public JavaConstant forObject(Object object) {
            return base.forObject(object);
        }

        @Override
        public <T> T asObject(Class<T> type, JavaConstant constant) {
            return base.asObject(type, constant);
        }

        @Override
        public JavaConstant forBoxed(JavaKind kind, Object value) {
            return base.forBoxed(kind, value);
        }

        @Override
        public <T> T getInjectedNodeIntrinsicParameter(Class<T> type) {
            return null;
        }

        @Override
        public Class<?> originalClass(ResolvedJavaType type) {
            return base.originalClass(type);
        }

        @Override
        public Executable originalMethod(ResolvedJavaMethod method) {
            return base.originalMethod(method);
        }

        @Override
        public Field originalField(ResolvedJavaField field) {
            return base.originalField(field);
        }
    }

    static final class MetaAccessExtension implements tn.jdk.graal.compiler.core.common.spi.MetaAccessExtensionProvider {
        @Override
        public JavaKind getStorageKind(jdk.vm.ci.meta.JavaType type) {
            return type.getJavaKind();
        }

        @Override
        public boolean canConstantFoldDynamicAllocation(ResolvedJavaType type) {
            return type.isArray() || type.isInitialized();
        }

        @Override
        public boolean isGuaranteedSafepoint(ResolvedJavaMethod method, boolean isDirect) {
            return true;
        }

        @Override
        public boolean isLambdaFormCompiled(ResolvedJavaMethod method) {
            return method instanceof InterpreterResolvedJavaMethod m && m.isLambdaFormCompiled();
        }

        @Override
        public boolean canVirtualize(ResolvedJavaType instanceType) {
            return true;
        }

        @Override
        public ResolvedJavaField getStaticFieldForAccess(JavaConstant base, long offset, JavaKind accessKind) {
            if (accessKind.getSlotCount() <= 0) {
                throw new IllegalArgumentException("Unexpected access kind: " + accessKind);
            }
            if (!(base instanceof com.oracle.svm.core.meta.SubstrateObjectConstant)) {
                return null;
            }
            Object storage = com.oracle.svm.core.meta.SubstrateObjectConstant.asObject(base);
            for (InterpreterResolvedObjectType type : ClassFileCode.RUNTIME_LOADED) {
                InterpreterResolvedJavaField field = staticField(type, storage, offset, accessKind);
                if (field != null) {
                    return field;
                }
            }
            InterpreterResolvedJavaField[] result = new InterpreterResolvedJavaField[1];
            com.oracle.svm.guest.staging.core.heap.Heap.getHeap().visitLoadedClasses(c -> {
                if (result[0] == null && com.oracle.svm.core.hub.DynamicHubUtils.getInterpreterType(
                                com.oracle.svm.guest.staging.core.hub.DynamicHub.fromClass(c)) instanceof InterpreterResolvedObjectType type) {
                    result[0] = staticField(type, storage, offset, accessKind);
                }
            });
            return result[0];
        }

        private static InterpreterResolvedJavaField staticField(InterpreterResolvedObjectType type, Object storage, long offset, JavaKind accessKind) {
            if (type.isArray()) {
                return null;
            }
            InterpreterResolvedJavaField field = type.findStaticFieldWithOffset(offset, accessKind);
            return field != null && type.getStaticStorage(accessKind.isPrimitive(), field.getInstalledLayerNum()) == storage ? field : null;
        }
    }
}
