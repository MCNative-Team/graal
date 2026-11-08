package tncrema;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.oracle.svm.core.hub.registry.ClassRegistries;
import com.oracle.svm.espresso.classfile.ClassfileParser;
import com.oracle.svm.espresso.classfile.ClassfileStream;
import com.oracle.svm.espresso.classfile.ParserField;
import com.oracle.svm.espresso.classfile.ParserKlass;
import com.oracle.svm.espresso.classfile.ParserMethod;
import com.oracle.svm.espresso.classfile.attributes.CodeAttribute;
import com.oracle.svm.interpreter.RuntimeInterpreterConstantPool;
import com.oracle.svm.interpreter.metadata.CremaMethodAccess;
import com.oracle.svm.interpreter.metadata.CremaResolvedJavaFieldImpl;
import com.oracle.svm.interpreter.metadata.CremaResolvedJavaMethodImpl;
import com.oracle.svm.interpreter.metadata.CremaResolvedObjectType;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaMethod;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedObjectType;

import jdk.vm.ci.meta.ExceptionHandler;
import jdk.vm.ci.meta.JavaType;
import jdk.vm.ci.meta.Local;
import jdk.vm.ci.meta.LocalVariableTable;
import jdk.vm.ci.meta.UnresolvedJavaType;

final class ClassFileCode implements java.util.function.Consumer<jdk.vm.ci.meta.ResolvedJavaType> {

    private static final int FIELD_NOT_INCLUDED = -1;

    private static boolean needsLocalVariables(InterpreterResolvedObjectType holder) {
        return holder.getName().startsWith("Ltn/com/oracle/svm/interpreter/Interpreter");
    }

    static final Set<InterpreterResolvedObjectType> RUNTIME_LOADED = ConcurrentHashMap.newKeySet();

    private final ClassFileAnnotations classFiles;
    private final Set<InterpreterResolvedObjectType> done = ConcurrentHashMap.newKeySet();

    ClassFileCode(ClassFileAnnotations classFiles) {
        this.classFiles = classFiles;
    }

    @Override
    public void accept(jdk.vm.ci.meta.ResolvedJavaType type) {
        if (type instanceof InterpreterResolvedObjectType holder) {
            install(holder);
        }
    }

    void install(InterpreterResolvedObjectType holder) {
        if (holder.isArray() || done.contains(holder)) {
            return;
        }
        if (holder instanceof CremaResolvedObjectType) {
            RUNTIME_LOADED.add(holder);
            return;
        }
        synchronized (holder) {
            if (done.contains(holder)) {
                return;
            }
            try {
                installClassFile(holder);
            } finally {
                done.add(holder);
            }
        }
    }

    private void installWithSupertypes(InterpreterResolvedObjectType type) {
        for (InterpreterResolvedObjectType t = type; t != null; t = t.getSuperclass()) {
            install(t);
            for (var i : t.getInterfaces()) {
                if (!done.contains(i)) {
                    installWithSupertypes((InterpreterResolvedObjectType) i);
                }
            }
        }
    }

    private void installClassFile(InterpreterResolvedObjectType holder) {
        InterpreterResolvedJavaMethod[] methods = holder.getAllDeclaredMethods();
        byte[] bytes = classFiles.classBytes(holder);
        if (bytes == null) {
            System.err.println("tncrema: WARNING: no class file of " + holder.toJavaName());
            return;
        }
        ParserKlass parsed;
        try {
            parsed = ClassfileParser.parse(ClassRegistries.getParsingContext(), new ClassfileStream(bytes, null), false, true, holder.getSymbolicType(), hasImageName(holder), false, false);
        } catch (com.oracle.svm.espresso.classfile.descriptors.ValidationException e) {
            throw new IllegalStateException("Invalid class file of " + holder.toJavaName(), e);
        }
        RuntimeInterpreterConstantPool pool = RuntimeInterpreterConstantPool.forClassFile(holder, parsed, this::installWithSupertypes);
        holder.setConstantPool(pool);
        List<InterpreterResolvedJavaField> missingFields = new ArrayList<>();
        for (ParserField pf : parsed.getFields()) {
            boolean found = false;
            for (InterpreterResolvedJavaField f : holder.getDeclaredFields()) {
                if (f.getName().equals(pf.getName().toString()) && f.getSymbolicType().toString().equals(pf.getType().toString())) {
                    f.installClassFileModifiers(pf.getFlags());
                    found = true;
                    break;
                }
            }
            if (!found) {
                missingFields.add(CremaResolvedJavaFieldImpl.createAtRuntime(holder, pf, FIELD_NOT_INCLUDED));
            }
        }
        if (!missingFields.isEmpty()) {
            missingFields.addAll(Arrays.asList(holder.getDeclaredFields()));
            holder.setDeclaredFields(missingFields.toArray(InterpreterResolvedJavaField.EMPTY_ARRAY));
            holder.sortDeclaredFields();
        }
        List<InterpreterResolvedJavaMethod> missingMethods = new ArrayList<>();
        Set<InterpreterResolvedJavaMethod> inClassFile = new java.util.HashSet<>();
        for (ParserMethod pm : parsed.getMethods()) {
            CodeAttribute code = (CodeAttribute) pm.getAttribute(CodeAttribute.NAME);
            if (pm.getName().toString().equals("<clinit>") && pm.getSignature().toString().equals("()V") && java.lang.reflect.Modifier.isStatic(pm.getFlags())) {
                holder.installClassFileInitializer(CremaResolvedJavaMethodImpl.create(holder, pm, InterpreterResolvedJavaMethod.VTBL_NO_DISPATCH));
                continue;
            }
            boolean found = false;
            for (InterpreterResolvedJavaMethod m : methods) {
                if (m.getSymbolicName().toString().equals(pm.getName().toString()) && m.getSymbolicSignature().toString().equals(pm.getSignature().toString())) {
                    found = true;
                    inClassFile.add(m);
                    m.installClassFileModifiers(pm.getFlags());
                    if (code == null) {
                        break;
                    }
                    m.installClassFileCode(code.getOriginalCode(), code.getMaxLocals(), code.getMaxStack() + 1,
                                    CremaMethodAccess.toJVMCI(code.getLineNumberTableAttribute()), exceptionHandlers(code, pool),
                                    needsLocalVariables(holder) ? localVariableTable(code) : null);
                    break;
                }
            }
            if (!found) {
                missingMethods.add(CremaResolvedJavaMethodImpl.create(holder, pm, InterpreterResolvedJavaMethod.VTBL_NO_DISPATCH));
            }
        }
        boolean hide = holder.getJavaClass() != Class.class && inClassFile.size() != methods.length;
        if (hide || !missingMethods.isEmpty()) {
            for (InterpreterResolvedJavaMethod m : methods) {
                if (!hide || inClassFile.contains(m) || m.isClassInitializer()) {
                    missingMethods.add(m);
                }
            }
            holder.setDeclaredMethods(missingMethods.toArray(InterpreterResolvedJavaMethod.EMPTY_ARRAY));
        }
    }

    private static boolean hasImageName(InterpreterResolvedObjectType holder) {
        return holder.getName().indexOf('+') >= 0 || holder.getJavaClass().isHidden();
    }

    private static LocalVariableTable localVariableTable(CodeAttribute code) {
        var locals = code.getLocalvariableTable().getLocals();
        Local[] result = new Local[locals.length];
        for (int i = 0; i < locals.length; i++) {
            var l = locals[i];
            result[i] = new Local(l.getNameAsString(), UnresolvedJavaType.create(l.getTypeAsString()), l.getStartBCI(), l.getEndBCI(), l.getSlot());
        }
        return new LocalVariableTable(result);
    }

    private static ExceptionHandler[] exceptionHandlers(CodeAttribute code, RuntimeInterpreterConstantPool pool) {
        var raw = code.getExceptionHandlers();
        ExceptionHandler[] result = new ExceptionHandler[raw.length];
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
        return result;
    }
}
