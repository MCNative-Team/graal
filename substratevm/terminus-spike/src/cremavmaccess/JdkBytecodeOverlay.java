package cremavmaccess;

import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.oracle.graal.pointsto.infrastructure.SubstitutionProcessor;
import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.espresso.classfile.ClassfileParser;
import com.oracle.svm.espresso.classfile.ClassfileStream;
import com.oracle.svm.espresso.classfile.ParserKlass;
import com.oracle.svm.espresso.classfile.ParserMethod;
import com.oracle.svm.espresso.classfile.attributes.Attribute;
import com.oracle.svm.espresso.classfile.attributes.CodeAttribute;
import com.oracle.svm.interpreter.RuntimeInterpreterConstantPool;
import com.oracle.svm.interpreter.metadata.BytecodeStream;
import com.oracle.svm.interpreter.metadata.CremaResolvedObjectType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;
import com.oracle.svm.util.OriginalMethodProvider;

import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.ConstantPool;
import jdk.vm.ci.meta.ExceptionHandler;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.LineNumberTable;
import jdk.vm.ci.meta.LocalVariableTable;
import jdk.vm.ci.meta.ProfilingInfo;
import jdk.vm.ci.meta.ResolvedJavaMethod;
import jdk.vm.ci.meta.ResolvedJavaType;
import jdk.vm.ci.meta.Signature;
import jdk.vm.ci.meta.SpeculationLog;
import jdk.vm.ci.meta.annotation.AnnotationsInfo;

final class JdkBytecodeOverlay extends SubstitutionProcessor {
    private static final int INVOKEDYNAMIC = 186;
    private static final ClassFile NO_CLASS_FILE = new ClassFile(null, null);

    private final Map<InterpreterResolvedObjectType, ClassFile> classFiles = new ConcurrentHashMap<>();
    private final Map<ResolvedJavaMethod, ResolvedJavaMethod> methods = new ConcurrentHashMap<>();
    private volatile FileSystem jrt;

    @Override
    public ResolvedJavaMethod lookup(ResolvedJavaMethod method) {
        if (!(method instanceof InterpreterResolvedJavaMethod original) || !(original.getDeclaringClass() instanceof InterpreterResolvedObjectType holder) ||
                        holder instanceof CremaResolvedObjectType) {
            return method;
        }
        return methods.computeIfAbsent(original, m -> createOverlay(original, holder));
    }

    private ResolvedJavaMethod createOverlay(InterpreterResolvedJavaMethod original, InterpreterResolvedObjectType holder) {
        ClassFile classFile = classFiles.computeIfAbsent(holder, this::loadClassFile);
        if (classFile == NO_CLASS_FILE) {
            return original;
        }
        CodeAttribute code = classFile.findCode(original.getName(), original.getSymbolicSignature().toString());
        if (code == null) {
            return original;
        }
        return new JdkBytecodeMethod(original, classFile.pool, code);
    }

    private ClassFile loadClassFile(InterpreterResolvedObjectType holder) {
        Class<?> clazz = holder.getJavaClass();
        Module module = clazz.getModule();
        ClassLoader loader = clazz.getClassLoader();
        if (!module.isNamed() || (loader != null && loader != ClassLoader.getPlatformClassLoader()) || clazz.isHidden()) {
            return NO_CLASS_FILE;
        }
        try {
            FileSystem fs = jrt();
            Path path = fs.getPath("/modules/" + module.getName() + "/" + clazz.getName().replace('.', '/') + ".class");
            if (!Files.exists(path)) {
                return NO_CLASS_FILE;
            }
            byte[] bytes = Files.readAllBytes(path);
            ParserKlass parsed = ClassfileParser.parse(ClassRegistries.getParsingContext(), new ClassfileStream(bytes, null), false, true, holder.getSymbolicType(), false, false, false);
            return new ClassFile(parsed, RuntimeInterpreterConstantPool.forClassFile(holder, parsed, null));
        } catch (IOException | com.oracle.svm.espresso.classfile.descriptors.ValidationException | RuntimeException | LinkageError e) {
            return NO_CLASS_FILE;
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

    private record ClassFile(ParserKlass parsed, RuntimeInterpreterConstantPool pool) {
        CodeAttribute findCode(String name, String signature) {
            for (ParserMethod m : parsed.getMethods()) {
                if (m.getName().toString().equals(name) && m.getSignature().toString().equals(signature)) {
                    for (Attribute a : m.getAttributes()) {
                        if (a instanceof CodeAttribute codeAttribute) {
                            return codeAttribute;
                        }
                    }
                    return null;
                }
            }
            return null;
        }
    }

    static final class JdkBytecodeMethod implements ResolvedJavaMethod, OriginalMethodProvider {
        private final InterpreterResolvedJavaMethod original;
        private final RuntimeInterpreterConstantPool pool;
        private final CodeAttribute codeAttribute;
        private final byte[] code;
        private volatile ExceptionHandler[] exceptionHandlers;

        JdkBytecodeMethod(InterpreterResolvedJavaMethod original, RuntimeInterpreterConstantPool pool, CodeAttribute codeAttribute) {
            this.original = original;
            this.pool = pool;
            this.codeAttribute = codeAttribute;
            this.code = compilerView(codeAttribute.getOriginalCode());
        }

        private static byte[] compilerView(byte[] classFileCode) {
            byte[] result = classFileCode.clone();
            for (int bci = 0; bci < BytecodeStream.endBCI(result); bci = BytecodeStream.nextBCI(result, bci)) {
                if (BytecodeStream.opcode(result, bci) == INVOKEDYNAMIC) {
                    BytecodeStream.patchIndyExtraCPI(result, bci, bci + 1);
                }
            }
            return result;
        }

        InterpreterResolvedJavaMethod getOriginal() {
            return original;
        }

        @Override
        public ResolvedJavaMethod unwrapTowardsOriginalMethod() {
            return original;
        }

        @Override
        public byte[] getCode() {
            return code;
        }

        @Override
        public int getCodeSize() {
            return code.length;
        }

        @Override
        public int getMaxLocals() {
            return codeAttribute.getMaxLocals();
        }

        @Override
        public int getMaxStackSize() {
            return codeAttribute.getMaxStack() + 1;
        }

        @Override
        public ConstantPool getConstantPool() {
            return pool;
        }

        @Override
        public ExceptionHandler[] getExceptionHandlers() {
            ExceptionHandler[] result = exceptionHandlers;
            if (result == null) {
                var raw = codeAttribute.getExceptionHandlers();
                result = new ExceptionHandler[raw.length];
                for (int i = 0; i < raw.length; i++) {
                    var h = raw[i];
                    int cpi = h.catchTypeCPI();
                    JavaType catchType = null;
                    if (cpi != 0 && "Ljava/lang/Throwable;".equals(String.valueOf(h.getCatchType()))) {
                        cpi = 0;
                    } else if (cpi != 0) {
                        catchType = pool.findClassAt(cpi);
                    }
                    result[i] = new ExceptionHandler(h.getStartBCI(), h.getEndBCI(), h.getHandlerBCI(), cpi, catchType);
                }
                exceptionHandlers = result;
            }
            return result;
        }

        @Override
        public LineNumberTable getLineNumberTable() {
            return com.oracle.svm.interpreter.metadata.CremaMethodAccess.toJVMCI(codeAttribute.getLineNumberTableAttribute());
        }

        @Override
        public LocalVariableTable getLocalVariableTable() {
            return null;
        }

        @Override
        public StackTraceElement asStackTraceElement(int bci) {
            return new StackTraceElement(original.getDeclaringClass().toJavaName(), getName(), null, -1);
        }

        @Override
        public String getName() {
            return original.getName();
        }

        @Override
        public Signature getSignature() {
            return original.getSignature();
        }

        @Override
        public ResolvedJavaType getDeclaringClass() {
            return original.getDeclaringClass();
        }

        @Override
        public int getModifiers() {
            return original.getModifiers();
        }

        @Override
        public boolean isSynthetic() {
            return original.isSynthetic();
        }

        @Override
        public boolean isVarArgs() {
            return original.isVarArgs();
        }

        @Override
        public boolean isBridge() {
            return original.isBridge();
        }

        @Override
        public boolean isDefault() {
            return original.isDefault();
        }

        @Override
        public boolean isDeclared() {
            return original.isDeclared();
        }

        @Override
        public boolean isClassInitializer() {
            return original.isClassInitializer();
        }

        @Override
        public boolean isConstructor() {
            return original.isConstructor();
        }

        @Override
        public boolean canBeStaticallyBound() {
            return original.canBeStaticallyBound();
        }

        @Override
        public ProfilingInfo getProfilingInfo(boolean includeNormal, boolean includeOSR) {
            return original.getProfilingInfo(includeNormal, includeOSR);
        }

        @Override
        public void reprofile() {
        }

        @Override
        public Type[] getGenericParameterTypes() {
            return original.getGenericParameterTypes();
        }

        @Override
        public boolean canBeInlined() {
            return true;
        }

        @Override
        public boolean hasNeverInlineDirective() {
            return false;
        }

        @Override
        public boolean shouldBeInlined() {
            return false;
        }

        @Override
        public Constant getEncoding() {
            return original.getEncoding();
        }

        @Override
        public boolean isInVirtualMethodTable(ResolvedJavaType resolved) {
            return original.isInVirtualMethodTable(resolved);
        }

        @Override
        public SpeculationLog getSpeculationLog() {
            return null;
        }

        @Override
        public AnnotationsInfo getParameterAnnotationInfo() {
            return original.getParameterAnnotationInfo();
        }

        @Override
        public AnnotationsInfo getAnnotationDefaultInfo() {
            return original.getAnnotationDefaultInfo();
        }

        @Override
        public <T> T getDeclaredAnnotationInfo(Function<AnnotationsInfo, T> parser) {
            return original.getDeclaredAnnotationInfo(parser);
        }

        @Override
        public AnnotationsInfo getTypeAnnotationInfo() {
            return original.getTypeAnnotationInfo();
        }

        @Override
        public String toString() {
            return "JdkBytecodeMethod<" + original + ">";
        }
    }
}
