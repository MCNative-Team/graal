package tncrema;

import java.lang.reflect.Field;

import org.graalvm.nativeimage.hosted.Feature;

public final class TnOuterFeature implements Feature {

    @Override
    public java.util.List<Class<? extends Feature>> getRequiredFeatures() {
        return java.util.List.of(com.oracle.svm.hosted.ServiceLoaderFeature.class);
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        keepServiceDescriptions();
        cut(access, "jdk.vm.ci.runtime.JVMCI", "runtime");
        cut(access, "jdk.vm.ci.hotspot.HotSpotJVMCIRuntime", "instance");
        DESKTOP_FIELDS.forEach((className, fields) -> fields.forEach(field -> cut(access, className, field)));
        cutAliased(access, "java.lang.invoke.LambdaForm", "DEBUG_NAMES");
        cutAliased(access, "java.lang.invoke.LambdaForm", "DEBUG_NAME_COUNTERS");
        registerJdkStaticFields(access);
        keepJvmciConstants(access);
        for (java.lang.reflect.Method m : Diagnostics.class.getDeclaredMethods()) {
            org.graalvm.nativeimage.hosted.RuntimeReflection.register(Diagnostics.class);
            org.graalvm.nativeimage.hosted.RuntimeReflection.register(m);
        }
        try {
            access.registerFieldValueTransformer(Class.forName("jdk.internal.util.ClassFileDumper").getDeclaredField("enabled"), (receiver, originalValue) -> false);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void keepServiceDescriptions() {
        for (String service : System.getProperty("tncrema.describedservices").split(",")) {
            com.oracle.svm.core.jdk.ServiceCatalogSupport.singleton().removeServicesFromServicesCatalog(service, java.util.Set.of());
        }
    }

    private static void keepJvmciConstants(BeforeAnalysisAccess access) {
        int kept = 0;
        try (var classes = java.nio.file.Files.walk(java.nio.file.Path.of(java.net.URI.create("jrt:/jdk.internal.vm.ci/jdk/vm/ci")))) {
            for (java.nio.file.Path p : (Iterable<java.nio.file.Path>) classes::iterator) {
                String name = p.toString().replaceFirst("^/?(modules/)?jdk.internal.vm.ci/", "");
                if (!name.matches("jdk/vm/ci/(aarch64|amd64|riscv64|code|meta)/.*\\.class")) {
                    continue;
                }
                Class<?> c = Class.forName(name.substring(0, name.length() - ".class".length()).replace('/', '.'), false, null);
                for (Field f : declaredFields(c)) {
                    if (f.getDeclaringClass() == jdk.vm.ci.code.TargetDescription.class && f.getName().equals("inlineObjects")) {
                        continue;
                    }
                    access.registerAsUnsafeAccessed(f);
                    kept++;
                }
            }
        } catch (java.io.IOException | ClassNotFoundException e) {
            throw new RuntimeException(e);
        }
        if (kept == 0) {
            throw new IllegalStateException("No fields found in jdk.internal.vm.ci");
        }
        System.out.println("tncrema: kept the storage of " + kept + " fields of JVMCI classes");
    }

    private static final java.util.Map<String, java.util.Set<String>> STATIC_FIELDS_READ_BY_NAME = java.util.Map.ofEntries(
                    java.util.Map.entry("java.lang.Module", java.util.Set.of("EVERYONE_MODULE", "ALL_UNNAMED_MODULE")),
                    java.util.Map.entry("java.lang.String", java.util.Set.of("COMPACT_STRINGS", "LATIN1", "UTF16")),
                    java.util.Map.entry("java.lang.Thread", java.util.Set.of("PRIMORDIAL_TID")),
                    java.util.Map.entry("java.lang.Throwable", java.util.Set.of("UNASSIGNED_STACK")),
                    java.util.Map.entry("java.security.Provider", java.util.Set.of("knownEngines")),
                    java.util.Map.entry("sun.security.x509.OIDMap", java.util.Set.of("nameMap")),
                    java.util.Map.entry("java.lang.invoke.MethodHandleImpl", java.util.Set.of("HANDLES", "NFS")),
                    java.util.Map.entry("java.lang.invoke.Invokers", java.util.Set.of("NFS")),
                    java.util.Map.entry("java.lang.invoke.BoundMethodHandle", java.util.Set.of("SPECIALIZER")),
                    java.util.Map.entry("java.lang.invoke.MethodHandleNatives$Constants", java.util.Set.of("ACCESS_VM_ANNOTATIONS", "HIDDEN_CLASS", "NESTMATE_CLASS", "STRONG_LOADER_LINK")),
                    java.util.Map.entry("java.lang.invoke.LambdaForm$BasicType", java.util.Set.of("ALL_TYPES")));

    private static final java.util.Set<String> INSTANCE_FIELDS_READ = java.util.Set.of(
                    "java.lang.Module", "java.lang.ModuleLayer", "java.lang.module.ModuleReference", "jdk.internal.module.ModuleReferenceImpl",
                    "jdk.internal.loader.BuiltinClassLoader", "jdk.internal.module.ServicesCatalog");

    private static Field[] declaredFields(Class<?> c) {
        try {
            java.lang.reflect.Method m = Class.class.getDeclaredMethod("getDeclaredFields0", boolean.class);
            m.setAccessible(true);
            return (Field[]) m.invoke(c, false);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static void registerJdkStaticFields(BeforeAnalysisAccess access) {
        String list = System.getProperty("tncrema.jdkclasses");
        if (list == null) {
            return;
        }
        int registered = 0;
        try {
            java.util.Set<String> names = new java.util.TreeSet<>(java.nio.file.Files.readAllLines(java.nio.file.Path.of(list)));
            names.addAll(STATIC_FIELDS_READ_BY_NAME.keySet());
            names.addAll(INSTANCE_FIELDS_READ);
            for (String name : names) {
                Class<?> c;
                try {
                    c = Class.forName(name, false, null);
                } catch (ClassNotFoundException | LinkageError e) {
                    continue;
                }
                for (Field f : declaredFields(c)) {
                    org.graalvm.nativeimage.hosted.RuntimeReflection.register(f);
                    registered++;
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        if (INSTANCE_FIELDS_READ.contains(name)) {
                            access.registerAsUnsafeAccessed(f);
                        }
                    } else {
                        if (STATIC_FIELDS_READ_BY_NAME.getOrDefault(name, java.util.Set.of()).contains(f.getName())) {
                            access.registerAsUnsafeAccessed(f);
                        }
                    }
                }
            }
        } catch (java.io.IOException | LinkageError e) {
            throw new RuntimeException(e);
        }
        System.out.println("tncrema: registered " + registered + " JDK fields for reflection");
    }

    private static boolean isGenerated(Class<?> c) {
        return c.isHidden() || java.lang.reflect.Proxy.isProxyClass(c) || c.getName().startsWith("java.lang.invoke.BoundMethodHandle$Species_");
    }

    private final java.util.Set<Class<?>> keptFields = new java.util.HashSet<>();

    @Override
    public void duringAnalysis(DuringAnalysisAccess access) {
        for (var type : ((com.oracle.svm.hosted.FeatureImpl.DuringAnalysisAccessImpl) access).getUniverse().getTypes()) {
            if (!type.isReachable() || !type.isInstanceClass()) {
                continue;
            }
            Class<?> c = com.oracle.svm.util.OriginalClassProvider.getJavaClass(type);
            if (!isGenerated(c) || !keptFields.add(c)) {
                continue;
            }
            for (Field f : declaredFields(c)) {
                access.registerAsUnsafeAccessed(f);
                access.requireAnalysisIteration();
            }
        }
    }

    @Override
    public void afterAnalysis(AfterAnalysisAccess access) {
        reportIncompleteModules(((com.oracle.svm.hosted.FeatureImpl.AfterAnalysisAccessImpl) access).getUniverse());
        java.nio.file.Path out = java.nio.file.Path.of(System.getProperty("tncrema.generated"));
        int saved = 0;
        java.util.List<String> missing = new java.util.ArrayList<>();
        try {
            java.lang.reflect.Method proxyGenerator = Class.forName("java.lang.reflect.ProxyGenerator").getDeclaredMethod("generateProxyClass", ClassLoader.class, String.class, java.util.List.class, int.class);
            proxyGenerator.setAccessible(true);
            for (var type : ((com.oracle.svm.hosted.FeatureImpl.AfterAnalysisAccessImpl) access).getUniverse().getTypes()) {
                if (!type.isReachable() || !type.isInstanceClass()) {
                    continue;
                }
                Class<?> c = com.oracle.svm.util.OriginalClassProvider.getJavaClass(type);
                byte[] bytes;
                if (java.lang.reflect.Proxy.isProxyClass(c)) {
                    bytes = (byte[]) proxyGenerator.invoke(null, c.getClassLoader(), c.getName(), java.util.List.of(c.getInterfaces()), c.getModifiers());
                } else if (isGenerated(c)) {
                    bytes = dumped(c);
                } else {
                    continue;
                }
                if (bytes == null) {
                    missing.add(c.getName());
                    continue;
                }
                String name = type.getName().substring(1, type.getName().length() - 1).replaceFirst("[./](0x[0-9a-f]+|s[0-9a-f]+)$", "+$1");
                java.nio.file.Path file = out.resolve(name + ".class");
                java.nio.file.Files.createDirectories(file.getParent());
                java.nio.file.Files.write(file, bytes);
                saved++;
            }
        } catch (ReflectiveOperationException | java.io.IOException e) {
            throw new RuntimeException(e);
        }
        System.out.println("tncrema: saved the class files of " + saved + " generated classes, " + missing.size() + " not found " + missing.subList(0, Math.min(10, missing.size())));
        if (saved == 0) {
            throw new IllegalStateException("No generated classes found");
        }
    }

    private static void reportIncompleteModules(com.oracle.graal.pointsto.meta.AnalysisUniverse universe) {
        java.util.Set<String> complete = java.util.Set.of(System.getProperty("tncrema.completemodules", "").split(" "));
        java.util.Map<String, java.util.List<com.oracle.graal.pointsto.meta.AnalysisType>> incomplete = new java.util.TreeMap<>();
        for (var type : universe.getTypes()) {
            if (!type.isReachable() || type.isArray() || type.isPrimitive()) {
                continue;
            }
            Module module = com.oracle.svm.util.OriginalClassProvider.getJavaClass(type).getModule();
            if (module.getLayer() == ModuleLayer.boot() && module.getName().matches("java\\..*|jdk\\..*") && !module.getName().startsWith("jdk.graal.") && !complete.contains(module.getName())) {
                incomplete.computeIfAbsent(module.getName(), m -> new java.util.ArrayList<>()).add(type);
            }
        }
        incomplete.forEach((module, types) -> {
            System.out.println("tncrema: incomplete module " + module + ": " + types.size() + " classes");
            if (module.equals("jdk.internal.vm.ci")) {
                return;
            }
            types.sort(java.util.Comparator.comparingInt(com.oracle.graal.pointsto.meta.AnalysisType::getId));
            for (var type : types.subList(0, Math.min(12, types.size()))) {
                StringBuilder line = new StringBuilder("tncrema:   ").append(type.toJavaName()).append(" <- ");
                Object reason = type.getReachableReason();
                for (int i = 0; reason != null && i < 8; i++) {
                    line.append(reason).append(" <- ");
                    reason = reason instanceof com.oracle.graal.pointsto.ObjectScanner.ScanReason scan ? scan.getPrevious() : null;
                }
                System.out.println(line.toString().replace('\n', ' '));
            }
        });
    }

    private static byte[] dumped(Class<?> c) throws java.io.IOException {
        String dotted = c.getName().replaceFirst("/(0x[0-9a-f]+)$", ".$1") + ".class";
        String file = c.getName().replace('.', '/').replaceFirst("/(0x[0-9a-f]+)$", ".$1") + ".class";
        for (String dir : new String[]{"DUMP_LAMBDA_PROXY_CLASS_FILES", "DUMP_METHOD_HANDLE_INTERNALS", "DUMP_CLASS_FILES", "DUMP_MH_PROXY_CLASSFILES", "stringConcatClasses"}) {
            for (String name : new String[]{file, dotted}) {
                java.nio.file.Path path = java.nio.file.Path.of(dir, name);
                if (java.nio.file.Files.exists(path)) {
                    return java.nio.file.Files.readAllBytes(path);
                }
            }
        }
        java.nio.file.Path jrt = java.nio.file.Path.of(java.net.URI.create("jrt:/java.base/" + file));
        return java.nio.file.Files.exists(jrt) ? java.nio.file.Files.readAllBytes(jrt) : null;
    }

    private static final java.util.Map<String, java.util.List<String>> DESKTOP_FIELDS = java.util.Map.of(
                    "jdk.internal.access.SharedSecrets", java.util.List.of("javaBeansAccess", "javaAWTFontAccess"),
                    "jdk.internal.icu.text.BidiBase$TextAttributeConstants", java.util.List.of("jafa", "RUN_DIRECTION", "NUMERIC_SHAPING", "BIDI_EMBEDDING"),
                    "jdk.internal.icu.text.BidiBase$NumericShapings", java.util.List.of("jafa"));

    private static void cut(BeforeAnalysisAccess access, String className, String fieldName) {
        try {
            Field field = Class.forName(className).getDeclaredField(fieldName);
            access.registerFieldValueTransformer(field, (receiver, originalValue) -> null);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Like {@link #cut}, for a field that already has a transformer from an {@code @Alias}. The class
     * file dump flags of the outer build enable debug names, and the substitution of LambdaForm then
     * leaves empty maps in the image. That would keep debug names enabled in the native builder and
     * in the images it builds, so the maps must be null.
     */
    @SuppressWarnings("unchecked")
    private static void cutAliased(BeforeAnalysisAccess access, String className, String fieldName) {
        try {
            Field field = Class.forName(className).getDeclaredField(fieldName);
            var analysisField = ((com.oracle.svm.hosted.FeatureImpl.BeforeAnalysisAccessImpl) access).getMetaAccess().lookupJavaField(field);
            if (analysisField.getFieldValueInterceptor() != null) {
                throw new IllegalStateException("The value of " + field + " was already read");
            }
            var original = com.oracle.svm.util.OriginalFieldProvider.getOriginalField(analysisField);
            var support = com.oracle.svm.hosted.ameta.FieldValueInterceptionSupport.singleton();
            Field interceptors = support.getClass().getDeclaredField("fieldValueInterceptors");
            interceptors.setAccessible(true);
            ((java.util.Map<Object, Object>) interceptors.get(support)).put(original, new com.oracle.svm.hosted.substitute.FieldValueTransformation(
                            com.oracle.svm.util.OriginalClassProvider.getOriginalType(original.getType()),
                            com.oracle.svm.core.fieldvaluetransformer.ConstantValueFieldValueTransformer.defaultValueForField(original)));
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }
}
