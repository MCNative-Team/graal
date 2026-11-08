package tncrema;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;

@TargetClass(className = "jdk.vm.ci.hotspot.HotSpotJVMCIRuntime")
final class Target_jdk_vm_ci_hotspot_HotSpotJVMCIRuntime {
    @Substitute
    public static jdk.vm.ci.hotspot.HotSpotJVMCIRuntime runtime() {
        throw new UnsupportedOperationException("No HotSpot JVMCI runtime in a native image");
    }
}

@TargetClass(className = "jdk.vm.ci.runtime.JVMCI")
final class Target_jdk_vm_ci_runtime_JVMCI {
    @Substitute
    public static jdk.vm.ci.runtime.JVMCIRuntime getRuntime() {
        throw new UnsupportedOperationException("No JVMCI runtime in a native image");
    }
}

@TargetClass(className = "tn.jdk.graal.compiler.hotspot.HotSpotTTYStreamProvider")
final class Target_tn_jdk_graal_compiler_hotspot_HotSpotTTYStreamProvider {
    @Substitute
    public java.io.PrintStream getStream() {
        return System.err;
    }
}

final class NoHotSpotJVMCI {
}
