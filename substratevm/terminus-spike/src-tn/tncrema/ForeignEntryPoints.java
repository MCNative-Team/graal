package tncrema;

import com.oracle.svm.core.foreign.NativeEntryPointInfo;
import com.oracle.svm.core.meta.SubstrateObjectConstant;

import jdk.vm.ci.meta.JavaConstant;
import tn.com.oracle.svm.core.foreign.NativeEntryPointHelper;
import tn.com.oracle.svm.core.foreign.NativeEntryPointHelper.EntryPointArguments;

/**
 * The guest JDK is this image's JDK, so a {@code NativeEntryPoint} that the image build creates is
 * one of this image, made by its {@code NativeEntryPoint} substitution, which does not fill
 * {@code NEP_CACHE}. This gives the guest the arguments that the substitution recorded.
 */
final class ForeignEntryPoints {
    static void install() {
        NativeEntryPointHelper.setEntryPointArgumentsSource(ForeignEntryPoints::arguments);
    }

    private static EntryPointArguments arguments(JavaConstant constant) {
        if (!(constant instanceof SubstrateObjectConstant) || !(SubstrateObjectConstant.asObject(constant) instanceof jdk.internal.foreign.abi.NativeEntryPoint nep)) {
            return null;
        }
        NativeEntryPointInfo info = NativeEntryPointInfo.ofEntryPoint(nep);
        if (info == null) {
            return null;
        }
        return new EntryPointArguments(info.parametersAssignment(), info.returnsAssignment(), info.methodType(), info.needsReturnBuffer(),
                        NativeEntryPointInfo.captureMaskOfEntryPoint(nep), !info.skipsTransition(), info.allowHeapAccess());
    }
}
