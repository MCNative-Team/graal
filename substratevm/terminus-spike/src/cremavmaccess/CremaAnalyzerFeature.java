package cremavmaccess;

import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentHashMap;

import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.graalvm.nativeimage.hosted.RuntimeResourceAccess;

import com.oracle.svm.shared.util.ReflectionUtil;

public final class CremaAnalyzerFeature implements Feature {

    private static final String[][] RESET_TO_EMPTY_CONCURRENT_MAP = {
                    {"jdk.graal.compiler.annotation.AnnotationValueType", "ANNOTATION_TYPES"},
    };

    private static final String[][] RESET_TO_NEW_INSTANCE = {
                    {"jdk.graal.compiler.nodes.GraphEncoder", "GLOBAL_NODE_CLASS_MAP"},
    };

    private static final String[] GUEST_ELEMENTS_LOOKUPS = {
                    "com.oracle.svm.guest.staging.c.function.CEntryPointOptions$NoCallerEpilogue",
                    "com.oracle.svm.guest.staging.jdk.InternalVMMethod",
                    "com.oracle.svm.guest.staging.option.RuntimeOptionKey",
                    "com.oracle.svm.shared.Uninterruptible",
                    "java.lang.foreign.AddressLayout",
                    "java.lang.foreign.MemorySegment",
                    "java.lang.invoke.DirectMethodHandle",
                    "java.lang.invoke.DirectMethodHandle$Accessor",
                    "java.lang.invoke.DirectMethodHandle$StaticAccessor",
                    "java.lang.invoke.Invokers",
                    "java.util.Map$Entry",
                    "jdk.internal.foreign.abi.NativeEntryPoint",
                    "jdk.internal.foreign.abi.NativeEntryPoint$CacheKey",
                    "jdk.internal.foreign.abi.SoftReferenceCache",
                    "jdk.internal.foreign.abi.SoftReferenceCache$Node",
                    "jdk.internal.foreign.abi.VMStorage",
                    "jdk.internal.foreign.AbstractMemorySegmentImpl",
                    "jdk.internal.loader.ClassLoaders",
                    "sun.invoke.util.ValueConversions",
    };

    private static final String[] OPTION_DESCRIPTORS = {
                    "com.oracle.graal.pointsto.api.PointstoOptions_OptionDescriptors",
                    "com.oracle.graal.pointsto.heap.HeapSnapshotVerifier_Options_OptionDescriptors",
                    "com.oracle.graal.pointsto.phases.InlineBeforeAnalysis_Options_OptionDescriptors",
                    "com.oracle.graal.pointsto.reports.AnalysisReportsOptions_OptionDescriptors",
                    "com.oracle.graal.pointsto.results.StrengthenGraphs_Options_OptionDescriptors",
                    "com.oracle.graal.pointsto.standalone.features.StandaloneAnalysisFeatureManager_Options_OptionDescriptors",
                    "com.oracle.graal.pointsto.standalone.StandaloneOptions_OptionDescriptors",
    };

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        for (String[] entry : RESET_TO_EMPTY_CONCURRENT_MAP) {
            Field field = ReflectionUtil.lookupField(access.findClassByName(entry[0]), entry[1]);
            access.registerFieldValueTransformer(field, (receiver, originalValue) -> new ConcurrentHashMap<>());
        }
        for (String[] entry : RESET_TO_NEW_INSTANCE) {
            Field field = ReflectionUtil.lookupField(access.findClassByName(entry[0]), entry[1]);
            Class<?> type = field.getType();
            access.registerFieldValueTransformer(field, (receiver, originalValue) -> ReflectionUtil.newInstance(type));
        }
        for (String name : GUEST_ELEMENTS_LOOKUPS) {
            Class<?> clazz = access.findClassByName(name);
            if (clazz != null) {
                RuntimeReflection.register(clazz);
            }
        }
        RuntimeReflection.register(ReflectionUtil.lookupConstructor(access.findClassByName("com.oracle.graal.pointsto.standalone.StandaloneCommonPoolWorkerThreadFactory")));
        access.registerSubtypeReachabilityHandler((a, nodeClass) -> {
            try {
                RuntimeReflection.register(nodeClass.getDeclaredField("TYPE"));
            } catch (NoSuchFieldException e) {
            }
        }, access.findClassByName("jdk.graal.compiler.graph.Node"));
        registerAnalysisFieldsForReflection(access, "com.oracle.graal.pointsto.meta.AnalysisType");
        registerAnalysisFieldsForReflection(access, "com.oracle.graal.pointsto.standalone.PointsToAnalyzer");
        registerProviders(access, "jdk.graal.compiler.options.OptionDescriptors", OPTION_DESCRIPTORS);
        registerProviders(access, "jdk.graal.compiler.vmaccess.VMAccess$Builder", new String[]{CremaVMAccessBuilder.class.getName()});
    }

    private static void registerAnalysisFieldsForReflection(BeforeAnalysisAccess access, String anchorClassName) {
        Class<?> anchor = access.findClassByName(anchorClassName);
        java.net.URL location = anchor.getProtectionDomain().getCodeSource().getLocation();
        try (java.util.jar.JarFile jar = new java.util.jar.JarFile(new java.io.File(location.toURI()))) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.equals("module-info.class")) {
                    continue;
                }
                Class<?> clazz = access.findClassByName(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
                if (clazz == null) {
                    continue;
                }
                try {
                    RuntimeReflection.register(clazz);
                    RuntimeReflection.register(clazz.getDeclaredFields());
                } catch (LinkageError e) {
                }
            }
        } catch (java.io.IOException | java.net.URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    private static void registerProviders(BeforeAnalysisAccess access, String service, String[] providers) {
        StringBuilder classPathProviders = new StringBuilder();
        Module classPathModule = null;
        for (String name : providers) {
            Class<?> provider = access.findClassByName(name);
            RuntimeReflection.register(provider);
            RuntimeReflection.register(ReflectionUtil.lookupConstructor(provider));
            RuntimeReflection.registerForReflectiveInstantiation(provider);
            if (!provider.getModule().isNamed()) {
                classPathModule = provider.getModule();
                classPathProviders.append(name).append('\n');
            }
        }
        if (classPathModule != null) {
            RuntimeResourceAccess.addResource(classPathModule, "META-INF/services/" + service, classPathProviders.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
