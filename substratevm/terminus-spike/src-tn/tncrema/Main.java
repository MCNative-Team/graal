package tncrema;

import tn.jdk.graal.compiler.hostvmaccess.HostVMAccessBuilder;

public final class Main {
    static final ClassFileAnnotations CLASS_FILES = new ClassFileAnnotations();

    public static void main(String[] args) {
        if (!"false".equals(System.getProperty("tncrema.monitorDeflation"))) {
            /*
             * The analysis locks the bins of millions of ConcurrentHashMaps, and each keeps its
             * monitor for life without deflation: millions of objects, hundreds of MiB.
             */
            com.oracle.svm.core.monitor.MultiThreadedMonitorSupport.startIdleMonitorDeflation(2000, 500_000);
        }
        com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType.setListedFields(CLASS_FILES::declaredInClassFile);
        HostVMAccessBuilder.setNativeHost(new CremaNativeHost());
        ForeignEntryPoints.install();
        com.oracle.svm.interpreter.metadata.InterpreterAnnotated.setAnnotationsSource(CLASS_FILES);
        com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField.setConstantValueSource(CLASS_FILES::constantValue);
        ClassFileCode classFileCode = new ClassFileCode(CLASS_FILES);
        tn.com.oracle.graal.pointsto.infrastructure.NativeHostSupport.setTypeUseListener(classFileCode);
        com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType.setMissingConstantPoolHandler(classFileCode::install);
        var metaAccess = CremaProviders.create().getMetaAccess();
        for (Class<?> c : new Class<?>[]{
                        tn.com.oracle.svm.core.code.FactoryMethodHolder.class,
                        tn.com.oracle.svm.core.code.FactoryThrowMethodHolder.class,
                        tn.com.oracle.svm.core.code.IsolateEnterStub.class,
                        tn.com.oracle.svm.core.jni.JNIJavaCallTrampolineHolder.class,
                        tn.com.oracle.svm.core.jni.JNIJavaCallVariantWrapperHolder.class,
                        tn.com.oracle.svm.core.jni.JNIJavaCallWrapperHolder.class,
                        tn.com.oracle.svm.core.reflect.ReflectionAccessorHolder.class,
                        tn.com.oracle.svm.core.sboutlining.OutlinedSBMethodHolder.class,
                        tn.com.oracle.svm.core.foreign.DowncallStubsHolder.class,
                        tn.com.oracle.svm.core.foreign.UpcallStubsHolder.class,
                        java.lang.invoke.MethodHandle.class,
                        java.lang.invoke.VarHandle.class}) {
            classFileCode.accept(metaAccess.lookupJavaType(c));
        }
        com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType.setRecordComponentsSource(CLASS_FILES::recordComponents);
        tn.com.oracle.graal.pointsto.infrastructure.NativeHostSupport.setHiddenClasses(Main::isOuterClass);
        tn.com.oracle.svm.hosted.NativeImageGeneratorRunner.main(args);
    }

    static boolean isOuterClass(Class<?> c) {
        if (c.getPackageName().equals("tncrema")) {
            return true;
        }
        String module = c.getModule().getName();
        return module != null && (module.startsWith("org.graalvm.") || module.startsWith("jdk.graal.") || module.startsWith("com.oracle."));
    }
}
