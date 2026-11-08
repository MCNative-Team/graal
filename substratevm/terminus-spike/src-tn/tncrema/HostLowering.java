package tncrema;

import jdk.vm.ci.code.TargetDescription;
import jdk.vm.ci.meta.JavaKind;
import tn.jdk.graal.compiler.core.common.memory.MemoryExtendKind;
import tn.jdk.graal.compiler.graph.Node;
import tn.jdk.graal.compiler.nodes.ValueNode;
import tn.jdk.graal.compiler.nodes.gc.BarrierSet;
import tn.jdk.graal.compiler.nodes.memory.ExtendableMemoryAccess;
import tn.jdk.graal.compiler.nodes.memory.address.AddressNode;
import tn.jdk.graal.compiler.nodes.spi.LoweringProvider;
import tn.jdk.graal.compiler.nodes.spi.LoweringTool;
import tn.jdk.graal.compiler.options.OptionValues;

final class HostLowering implements LoweringProvider {
    private final jdk.graal.compiler.nodes.spi.LoweringProvider image;

    HostLowering(jdk.graal.compiler.nodes.spi.LoweringProvider image) {
        this.image = image;
    }

    private static UnsupportedOperationException noLowering() {
        return new UnsupportedOperationException("The relocated builder does not compile for its host");
    }

    @Override
    public void lower(Node n, LoweringTool tool) {
        throw noLowering();
    }

    @Override
    public ValueNode reconstructArrayIndex(JavaKind elementKind, AddressNode address) {
        throw noLowering();
    }

    @Override
    public BarrierSet getBarrierSet() {
        throw noLowering();
    }

    @Override
    public Integer smallestCompareWidth() {
        return image.smallestCompareWidth();
    }

    @Override
    public boolean supportsBulkZeroingOfEden() {
        return image.supportsBulkZeroingOfEden();
    }

    @Override
    public boolean supportsOptimizedFilling(OptionValues options) {
        return false;
    }

    @Override
    public boolean supportsImplicitNullChecks() {
        return image.supportsImplicitNullChecks();
    }

    @Override
    public boolean writesStronglyOrdered() {
        return image.writesStronglyOrdered();
    }

    @Override
    public TargetDescription getTarget() {
        return image.getTarget();
    }

    @Override
    public boolean divisionOverflowIsJVMSCompliant() {
        return image.divisionOverflowIsJVMSCompliant();
    }

    @Override
    public boolean narrowsUseCastValue() {
        return image.narrowsUseCastValue();
    }

    @Override
    public boolean supportsFoldingExtendIntoAccess(ExtendableMemoryAccess access, MemoryExtendKind extendKind) {
        return false;
    }
}
