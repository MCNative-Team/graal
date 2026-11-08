package cremavmaccess;

import com.oracle.svm.guest.staging.core.hub.DynamicHub;
import com.oracle.svm.core.meta.SubstrateObjectConstant;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaField;
import com.oracle.svm.interpreter.metadata.InterpreterResolvedJavaType;

import jdk.internal.misc.Unsafe;

import jdk.vm.ci.meta.Constant;
import jdk.vm.ci.meta.JavaConstant;
import jdk.vm.ci.meta.JavaKind;
import jdk.vm.ci.meta.MemoryAccessProvider;

final class CremaDebug {
    static volatile Object lastSource;
    static volatile Class<?> lastClass;

    private static int dumped;

    static synchronized void dump(JavaConstant c) {
        if (dumped == 0) {
            InterpreterResolvedJavaType t = (InterpreterResolvedJavaType) com.oracle.svm.core.hub.DynamicHubUtils.getInterpreterType(DynamicHub.fromClass(c.getClass()));
            for (InterpreterResolvedJavaType k = t; k != null; k = (InterpreterResolvedJavaType) k.getSuperclass()) {
                for (var f : k.getInstanceFields(false)) {
                    InterpreterResolvedJavaField jf = (InterpreterResolvedJavaField) f;
                    System.err.println("TEMP layout " + k.getName() + "." + jf.getName() + " offset=" + jf.getOffset() + " kind=" + jf.getJavaKind());
                }
            }
        }
        if (dumped++ < 8) {
            Unsafe u = Unsafe.getUnsafe();
            System.err.println("TEMP dsoc " + c.getClass().getSimpleName() + " +4=" + Integer.toHexString(u.getInt(c, 4L)) + " +8=" + Integer.toHexString(u.getInt(c, 8L)) + " +c=" +
                            Integer.toHexString(u.getInt(c, 12L)) + " obj=" + SubstrateObjectConstant.asObject(c).getClass().getName());
        }
    }

    static boolean trace(InterpreterResolvedJavaField f, Object receiver) {
        System.err.println("TEMP read " + Thread.currentThread().getName() + " " + f.getDeclaringClass().getName() + "." + f.getName() + "@" + f.getOffset() + " on " + receiver.getClass().getName() + (f.isStatic() ? " static" : ""));
        return false;
    }

    static JavaConstant check(JavaConstant c, Object source) {
        if (c instanceof SubstrateObjectConstant && !c.isNull()) {
            lastSource = source;
            Object o = SubstrateObjectConstant.asObject(c);
            lastClass = o.getClass();
        }
        return c;
    }

    static final class CheckedMemoryAccess implements MemoryAccessProvider {
        private final MemoryAccessProvider base;

        CheckedMemoryAccess(MemoryAccessProvider base) {
            this.base = base;
        }

        @Override
        public JavaConstant readPrimitiveConstant(JavaKind kind, Constant b, long displacement, int bits) {
            return base.readPrimitiveConstant(kind, b, displacement, bits);
        }

        @Override
        public JavaConstant readObjectConstant(Constant b, long displacement) {
            if (Boolean.getBoolean("crema.debug.mem")) {
                System.err.println("TEMP readObjectConstant " + b + " +" + displacement);
            }
            return check(base.readObjectConstant(b, displacement), "readObjectConstant+" + displacement);
        }
    }
}
