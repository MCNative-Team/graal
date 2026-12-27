package tncrema;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.oracle.svm.espresso.classfile.attributes.ConstantValueAttribute;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;

import jdk.vm.ci.meta.ConstantPool;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaField;
import jdk.vm.ci.meta.JavaMethod;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.meta.annotation.AnnotationsInfo;
import com.oracle.svm.interpreter.metadata.InterpreterAnnotated;
import com.oracle.svm.interpreter.metadata.InterpreterAnnotated.AnnotationsKind;

final class ClassFileAnnotations implements InterpreterAnnotated.AnnotationsSource {

    private final List<ZipFile> jars;
    private record JarEntry(ZipFile zip, ZipEntry entry, int version) {
    }

    private static final String VERSIONS = "META-INF/versions/";

    private final Map<String, JarEntry> entryToJar = new HashMap<>();
    private final List<Path> directories = new java.util.ArrayList<>();
    private final Map<String, ClassInfo> classes = new ConcurrentHashMap<>();
    private volatile FileSystem jrt;

    ClassFileAnnotations() {
        String cp = System.getProperty("tncrema.classpath", "");
        jars = new java.util.ArrayList<>();
        for (String p : cp.split(File.pathSeparator)) {
            if (p.isEmpty()) {
                continue;
            }
            if (new File(p).isDirectory()) {
                directories.add(Path.of(p));
                continue;
            }
            try {
                java.util.jar.JarFile zip = new java.util.jar.JarFile(p, false);
                jars.add(zip);
                boolean multiRelease = zip.isMultiRelease();
                Map<String, JarEntry> entries = new HashMap<>();
                zip.stream().filter(e -> e.getName().endsWith(".class")).forEach(e -> {
                    String name = e.getName();
                    int version = 0;
                    if (multiRelease && name.startsWith(VERSIONS)) {
                        int end = name.indexOf('/', VERSIONS.length());
                        try {
                            version = Integer.parseInt(name.substring(VERSIONS.length(), end));
                        } catch (NumberFormatException | IndexOutOfBoundsException ex) {
                            return;
                        }
                        if (version > Runtime.version().feature()) {
                            return;
                        }
                        name = name.substring(end + 1);
                    }
                    JarEntry previous = entries.get(name);
                    if (previous == null || previous.version < version) {
                        entries.put(name, new JarEntry(zip, e, version));
                    }
                });
                entries.forEach(entryToJar::putIfAbsent);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Override
    public AnnotationsInfo get(InterpreterAnnotated element, AnnotationsKind kind) {
        InterpreterResolvedJavaType holder;
        String member;
        switch (element) {
            case InterpreterResolvedJavaType t -> {
                holder = t;
                member = null;
            }
            case InterpreterResolvedJavaMethod m -> {
                holder = m.getDeclaringClass();
                member = "m" + m.getName() + m.getSignature().toMethodDescriptor();
            }
            case InterpreterResolvedJavaField f -> {
                holder = f.getDeclaringClass();
                member = "f" + f.getName() + f.getType().getName();
            }
            default -> {
                return null;
            }
        }
        if (holder.isArray() || holder.isPrimitive()) {
            return null;
        }
        if (holder instanceof com.oracle.svm.interpreter.metadata.CremaResolvedObjectType) {
            return runtimeLoaded(element, kind, holder);
        }
        ClassInfo info = classInfo(holder);
        if (info == null) {
            return null;
        }
        Map<String, byte[]> attributes = member == null ? info.classAttributes : info.memberAttributes.get(member);
        byte[] bytes = attributes == null ? null : attributes.get(ATTRIBUTE_NAMES.get(kind));
        return bytes == null ? null : new AnnotationsInfo(bytes, info.pool, holder);
    }

    private record Parsed(java.util.function.Function<AnnotationsInfo, ?> parser, Object result) {
    }

    private final Map<InterpreterAnnotated, Parsed> parsed = new ConcurrentHashMap<>();

    @Override
    @SuppressWarnings("unchecked")
    public <T> T parseDeclared(InterpreterAnnotated element, java.util.function.Function<AnnotationsInfo, T> parser) {
        if (element instanceof InterpreterResolvedJavaMethod || element instanceof InterpreterResolvedJavaField) {
            InterpreterResolvedJavaType holder = element instanceof InterpreterResolvedJavaMethod m ? m.getDeclaringClass() : ((InterpreterResolvedJavaField) element).getDeclaringClass();
            if (!(holder instanceof com.oracle.svm.interpreter.metadata.CremaResolvedObjectType)) {
                ClassInfo info = classInfo(holder);
                if (info == null || info.memberAttributes.isEmpty()) {
                    return parser.apply(null);
                }
            }
        }
        Parsed entry = parsed.get(element);
        if (entry == null || !parser.equals(entry.parser)) {
            entry = new Parsed(parser, parser.apply(get(element, AnnotationsKind.DECLARED)));
            parsed.put(element, entry);
        }
        return (T) entry.result;
    }

    private static AnnotationsInfo runtimeLoaded(InterpreterAnnotated element, AnnotationsKind kind, InterpreterResolvedJavaType holder) {
        byte[] bytes = switch (element) {
            case com.oracle.svm.interpreter.metadata.CremaResolvedObjectType t -> switch (kind) {
                case DECLARED -> t.getRawAnnotations();
                case TYPE -> t.getRawTypeAnnotations();
                default -> null;
            };
            case com.oracle.svm.interpreter.metadata.CremaResolvedJavaMethodImpl m -> switch (kind) {
                case DECLARED -> m.getRawAnnotations();
                case TYPE -> m.getRawTypeAnnotations();
                case PARAMETER -> m.getRawParameterAnnotations();
                case DEFAULT -> m.getRawAnnotationDefault();
            };
            case com.oracle.svm.interpreter.metadata.CremaResolvedJavaFieldImpl f -> switch (kind) {
                case DECLARED -> f.getRawAnnotations();
                case TYPE -> f.getRawTypeAnnotations();
                default -> null;
            };
            default -> null;
        };
        return bytes == null ? null : new AnnotationsInfo(bytes, ((com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType) holder).getConstantPool(), holder);
    }

    private static final ClassInfo NO_CLASS_FILE = new ClassInfo(null, null, null, null);

    private ClassInfo classInfo(InterpreterResolvedJavaType holder) {
        ClassInfo info = classes.computeIfAbsent(holder.getName(), n -> {
            ClassInfo read = read(holder);
            return read == null ? NO_CLASS_FILE : read;
        });
        return info == NO_CLASS_FILE ? null : info;
    }

    private ClassInfo read(InterpreterResolvedJavaType type) {
        byte[] bytes = classBytes(type);
        try {
            return bytes == null ? null : parse(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    byte[] classBytes(InterpreterResolvedJavaType type) {
        String internal = type.getName();
        String resource = internal.substring(1, internal.length() - 1) + ".class";
        try {
            JarEntry jarEntry = entryToJar.get(resource);
            if (jarEntry != null) {
                try (InputStream in = jarEntry.zip.getInputStream(jarEntry.entry)) {
                    return in.readAllBytes();
                }
            }
            for (Path dir : directories) {
                Path file = dir.resolve(resource);
                if (Files.exists(file)) {
                    return Files.readAllBytes(file);
                }
            }
            Class<?> c = type.getJavaClass();
            Module module = c == null ? null : c.getModule();
            if (module != null && module.isNamed()) {
                Path path = jrt().getPath("/modules", module.getName(), resource);
                if (Files.exists(path)) {
                    return Files.readAllBytes(path);
                }
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private FileSystem jrt() {
        FileSystem fs = jrt;
        if (fs == null) {
            synchronized (this) {
                fs = jrt;
                if (fs == null) {
                    jrt = fs = FileSystems.getFileSystem(URI.create("jrt:/"));
                }
            }
        }
        return fs;
    }

    private static final Map<AnnotationsKind, String> ATTRIBUTE_NAMES = Map.of(AnnotationsKind.DECLARED, "RuntimeVisibleAnnotations", AnnotationsKind.TYPE, "RuntimeVisibleTypeAnnotations",
                    AnnotationsKind.PARAMETER, "RuntimeVisibleParameterAnnotations", AnnotationsKind.DEFAULT, "AnnotationDefault");

    record ClassInfo(Pool pool, Map<String, byte[]> classAttributes, Map<String, Map<String, byte[]>> memberAttributes, java.util.Set<String> fieldNames) {
    }

    private static ClassInfo parse(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
        in.readInt();
        in.readUnsignedShort();
        in.readUnsignedShort();
        int count = in.readUnsignedShort();
        Object[] entries = new Object[count];
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> entries[i] = in.readUTF();
                case 3 -> entries[i] = JavaConstant.forInt(in.readInt());
                case 4 -> entries[i] = JavaConstant.forFloat(in.readFloat());
                case 5 -> {
                    entries[i] = JavaConstant.forLong(in.readLong());
                    i++;
                }
                case 6 -> {
                    entries[i] = JavaConstant.forDouble(in.readDouble());
                    i++;
                }
                case 8 -> entries[i] = new StringRef(in.readUnsignedShort());
                case 7, 16, 19, 20 -> in.skipBytes(2);
                case 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                case 15 -> in.skipBytes(3);
                default -> throw new IOException("bad constant pool tag " + tag);
            }
        }
        in.skipBytes(6);
        in.skipBytes(2 * in.readUnsignedShort());
        Map<String, Map<String, byte[]>> members = new HashMap<>();
        java.util.Set<String> fieldNames = new java.util.HashSet<>();
        for (char kind : new char[]{'f', 'm'}) {
            int n = in.readUnsignedShort();
            for (int i = 0; i < n; i++) {
                in.readUnsignedShort();
                String name = (String) entries[in.readUnsignedShort()];
                String desc = (String) entries[in.readUnsignedShort()];
                if (kind == 'f') {
                    fieldNames.add(name + ":" + desc);
                }
                Map<String, byte[]> attributes = attributes(in, entries);
                if (attributes != null) {
                    members.put(kind + name + desc, attributes);
                }
            }
        }
        Map<String, byte[]> classAttributes = attributes(in, entries);
        return new ClassInfo(usedEntries(entries, classAttributes, members.values()), classAttributes, Map.copyOf(members), java.util.Set.copyOf(fieldNames));
    }

    private static Pool usedEntries(Object[] entries, Map<String, byte[]> classAttributes, java.util.Collection<Map<String, byte[]>> memberAttributes) {
        java.util.BitSet used = new java.util.BitSet(entries.length);
        List<Map<String, byte[]>> all = new java.util.ArrayList<>(memberAttributes);
        if (classAttributes != null) {
            all.add(classAttributes);
        }
        for (Map<String, byte[]> attributes : all) {
            for (byte[] bytes : attributes.values()) {
                for (int i = 0; i + 1 < bytes.length; i++) {
                    int index = ((bytes[i] & 0xFF) << 8) | (bytes[i + 1] & 0xFF);
                    if (index < entries.length && entries[index] != null) {
                        used.set(index);
                        if (entries[index] instanceof StringRef ref) {
                            used.set(ref.utf8Index);
                        }
                    }
                }
            }
        }
        int[] indexes = used.stream().toArray();
        Object[] values = new Object[indexes.length];
        for (int i = 0; i < indexes.length; i++) {
            values[i] = entries[indexes[i]];
        }
        return new Pool(entries.length, indexes, values);
    }

    private static Map<String, byte[]> attributes(DataInputStream in, Object[] entries) throws IOException {
        Map<String, byte[]> result = null;
        int n = in.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            String name = (String) entries[in.readUnsignedShort()];
            int length = in.readInt();
            if (ATTRIBUTE_NAMES.containsValue(name) || "ConstantValue".equals(name) || "Record".equals(name)) {
                if (result == null) {
                    result = new HashMap<>();
                }
                result.put(name, in.readNBytes(length));
            } else {
                in.skipBytes(length);
            }
        }
        return result == null ? null : Map.copyOf(result);
    }

    record StringRef(int utf8Index) {
    }

    boolean declaredInClassFile(InterpreterResolvedJavaField field) {
        InterpreterResolvedJavaType holder = field.getDeclaringClass();
        ClassInfo info = classInfo(holder);
        return info == null ? !field.isHiddenField() : info.fieldNames.contains(field.getName() + ':' + field.getSymbolicType());
    }

    java.util.List<jdk.vm.ci.meta.ResolvedJavaRecordComponent> recordComponents(com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType holder) {
        ClassInfo info = classInfo(holder);
        byte[] bytes = info == null || info.classAttributes == null ? null : info.classAttributes.get("Record");
        if (bytes == null) {
            return null;
        }
        Pool pool = info.pool;
        try {
            DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
            int n = in.readUnsignedShort();
            java.util.List<jdk.vm.ci.meta.ResolvedJavaRecordComponent> result = new java.util.ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String name = pool.lookupUtf8(in.readUnsignedShort());
                String desc = pool.lookupUtf8(in.readUnsignedShort());
                int attributes = in.readUnsignedShort();
                AnnotationsInfo declaredAnnotations = null;
                AnnotationsInfo typeAnnotations = null;
                for (int a = 0; a < attributes; a++) {
                    String attribute = pool.lookupUtf8(in.readUnsignedShort());
                    byte[] content = in.readNBytes(in.readInt());
                    if (ATTRIBUTE_NAMES.get(AnnotationsKind.DECLARED).equals(attribute)) {
                        declaredAnnotations = new AnnotationsInfo(content, pool, holder);
                    } else if (ATTRIBUTE_NAMES.get(AnnotationsKind.TYPE).equals(attribute)) {
                        typeAnnotations = new AnnotationsInfo(content, pool, holder);
                    }
                }
                InterpreterResolvedJavaMethod accessor = null;
                for (InterpreterResolvedJavaMethod m : holder.getDeclaredMethods(false)) {
                    if (m.getName().equals(name) && m.getSignature().toMethodDescriptor().equals("()" + desc)) {
                        accessor = m;
                        break;
                    }
                }
                jdk.vm.ci.meta.JavaType type = accessor != null ? accessor.getSignature().getReturnType(holder) : jdk.vm.ci.meta.UnresolvedJavaType.create(desc);
                result.add(new ClassFileRecordComponent(holder, accessor, name, type, declaredAnnotations, typeAnnotations));
            }
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record ClassFileRecordComponent(InterpreterResolvedJavaType declaringRecord, InterpreterResolvedJavaMethod accessor, String name, jdk.vm.ci.meta.JavaType type,
                    AnnotationsInfo declaredAnnotations, AnnotationsInfo typeAnnotations)
                    implements jdk.vm.ci.meta.ResolvedJavaRecordComponent {
        @Override
        public jdk.vm.ci.meta.ResolvedJavaType getDeclaringRecord() {
            return declaringRecord;
        }

        @Override
        public jdk.vm.ci.meta.ResolvedJavaMethod getAccessor() {
            return accessor;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public jdk.vm.ci.meta.JavaType getType() {
            return type;
        }

        @Override
        public <T> T getDeclaredAnnotationInfo(java.util.function.Function<AnnotationsInfo, T> parser) {
            return parser == null ? null : parser.apply(declaredAnnotations);
        }

        @Override
        public AnnotationsInfo getTypeAnnotationInfo() {
            return typeAnnotations;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ClassFileRecordComponent other && declaringRecord.equals(other.declaringRecord) && name.equals(other.name);
        }

        @Override
        public int hashCode() {
            return 31 * declaringRecord.hashCode() + name.hashCode();
        }
    }

    JavaConstant constantValue(InterpreterResolvedJavaField field) {
        InterpreterResolvedJavaType holder = field.getDeclaringClass();
        if (!field.isStatic()) {
            return null;
        }
        if (field instanceof com.oracle.svm.interpreter.metadata.CremaResolvedJavaFieldImpl loaded) {
            return runtimeLoadedConstantValue(loaded);
        }
        ClassInfo info = classInfo(holder);
        Map<String, byte[]> attributes = info == null ? null : info.memberAttributes.get("f" + field.getName() + field.getType().getName());
        byte[] attribute = attributes == null ? null : attributes.get("ConstantValue");
        if (attribute == null) {
            return null;
        }
        Object entry = info.pool.lookupConstant(((attribute[0] & 0xFF) << 8) | (attribute[1] & 0xFF));
        if (entry instanceof StringRef ref) {
            return snippetReflection.forObject(info.pool.lookupUtf8(ref.utf8Index).intern());
        }
        JavaConstant c = (JavaConstant) entry;
        return switch (field.getJavaKind()) {
            case Boolean -> JavaConstant.forBoolean(c.asInt() != 0);
            case Byte -> JavaConstant.forByte((byte) c.asInt());
            case Short -> JavaConstant.forShort((short) c.asInt());
            case Char -> JavaConstant.forChar((char) c.asInt());
            default -> c;
        };
    }

    private JavaConstant runtimeLoadedConstantValue(com.oracle.svm.interpreter.metadata.CremaResolvedJavaFieldImpl field) {
        ConstantValueAttribute attribute = field.getAttribute(ConstantValueAttribute.NAME, ConstantValueAttribute.class);
        if (attribute == null) {
            return null;
        }
        var pool = field.getDeclaringClass().getConstantPool();
        int index = attribute.getConstantValueIndex();
        return switch (field.getJavaKind()) {
            case Boolean -> JavaConstant.forBoolean(pool.intAt(index) != 0);
            case Byte -> JavaConstant.forByte((byte) pool.intAt(index));
            case Short -> JavaConstant.forShort((short) pool.intAt(index));
            case Char -> JavaConstant.forChar((char) pool.intAt(index));
            case Int -> JavaConstant.forInt(pool.intAt(index));
            case Float -> JavaConstant.forFloat(pool.floatAt(index));
            case Long -> JavaConstant.forLong(pool.longAt(index));
            case Double -> JavaConstant.forDouble(pool.doubleAt(index));
            case Object -> snippetReflection.forObject(pool.resolveStringAt(index));
            default -> null;
        };
    }

    private final Map<String, int[]> switchMaps = new ConcurrentHashMap<>();

    int[] switchMap(InterpreterResolvedJavaField field) {
        InterpreterResolvedJavaType holder = field.getDeclaringClass();
        return switchMaps.computeIfAbsent(holder.getName() + "." + field.getName(), _ -> {
            byte[] bytes = classBytes(holder);
            return bytes == null ? null : readSwitchMap(bytes, field.getName(), holder.getJavaClass().getClassLoader());
        });
    }

    private static int[] readSwitchMap(byte[] classFile, String fieldName, ClassLoader loader) {
        var initializer = java.lang.classfile.ClassFile.of().parse(classFile).methods().stream().filter(m -> m.methodName().equalsString("<clinit>")).findFirst();
        if (initializer.isEmpty() || initializer.get().code().isEmpty()) {
            return null;
        }
        int[] table = null;
        boolean inTable = false;
        java.lang.classfile.instruction.FieldInstruction enumConstant = null;
        Integer caseNumber = null;
        for (var element : initializer.get().code().get()) {
            switch (element) {
                case java.lang.classfile.instruction.FieldInstruction f when f.opcode() == java.lang.classfile.Opcode.GETSTATIC -> {
                    if (f.name().stringValue().startsWith("$SwitchMap$")) {
                        inTable = f.name().equalsString(fieldName);
                    } else {
                        enumConstant = f;
                    }
                }
                case java.lang.classfile.instruction.ConstantInstruction c when c.constantValue() instanceof Integer i -> caseNumber = i;
                case java.lang.classfile.instruction.ArrayStoreInstruction _ -> {
                    if (!inTable) {
                        continue;
                    }
                    Enum<?>[] constants;
                    try {
                        constants = (Enum<?>[]) Class.forName(enumConstant.owner().asInternalName().replace('/', '.'), false, loader).getEnumConstants();
                    } catch (ClassNotFoundException e) {
                        throw new IllegalStateException("Enum of the switch table " + fieldName, e);
                    }
                    if (table == null) {
                        table = new int[constants.length];
                    }
                    for (Enum<?> constant : constants) {
                        if (enumConstant.name().equalsString(constant.name())) {
                            table[constant.ordinal()] = caseNumber;
                        }
                    }
                }
                default -> {
                }
            }
        }
        return table;
    }

    private volatile jdk.graal.compiler.api.replacements.SnippetReflectionProvider snippetReflection;

    void setSnippetReflection(jdk.graal.compiler.api.replacements.SnippetReflectionProvider snippetReflection) {
        this.snippetReflection = snippetReflection;
    }

    static final class Pool implements ConstantPool {
        private final int length;
        private final int[] indexes;
        private final Object[] values;

        Pool(int length, int[] indexes, Object[] values) {
            this.length = length;
            this.indexes = indexes;
            this.values = values;
        }

        @Override
        public int length() {
            return length;
        }

        @Override
        public String lookupUtf8(int cpi) {
            return (String) lookupConstant(cpi);
        }

        @Override
        public Object lookupConstant(int cpi) {
            int i = java.util.Arrays.binarySearch(indexes, cpi);
            if (i < 0) {
                throw new IllegalArgumentException("Constant pool entry " + cpi + " was not kept");
            }
            return values[i];
        }

        @Override
        public Object lookupConstant(int cpi, boolean resolve) {
            return lookupConstant(cpi);
        }

        @Override
        public void loadReferencedType(int cpi, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JavaType lookupReferencedType(int cpi, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JavaField lookupField(int cpi, ResolvedJavaMethod method, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JavaMethod lookupMethod(int cpi, int opcode, ResolvedJavaMethod caller) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<BootstrapMethodInvocation> lookupBootstrapMethodInvocations(boolean invokeDynamic) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JavaType lookupType(int cpi, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String lookupName(int cpi, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Signature lookupSignature(int cpi, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int lookupMethodHandleReferenceKind(int cpi) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int lookupMethodHandleReferenceIndex(int cpi) {
            throw new UnsupportedOperationException();
        }

        @Override
        public JavaConstant lookupAppendix(int rawIndex, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int decodeIndex(int rawIndex, int opcode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Tag getTag(int cpi) {
            throw new UnsupportedOperationException();
        }
    }
}
