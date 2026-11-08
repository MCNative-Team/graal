#!/bin/zsh
C=${0:a:h}; D=${C:h:h}; export JAVA_HOME=~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64
J=$D/substratevm/mxbuild/jdk25/dists/jdk21
EX=("${(@f)$(cat $C/exports.txt)}" "${(@f)$(sed "s/^/-J/" $C/exports.txt)}")
PRESERVE_BC="java.io.*.*,java.lang.*.*,java.math.*.*,java.net.*.*,java.nio.*.*,java.security.*.*,java.text.*.*,java.time.*.*,java.util.*.*,jdk.internal.*.*,sun.invoke.*.*,sun.net.*.*,sun.nio.*.*,sun.reflect.*.*,sun.security.*.*,sun.util.*.*"
OPT_EXCLUDE=$(cat $C/optexclude.txt)
cd $D/substratevm
exec ~/mx/mx native-image -cp "$J/standalone-pointsto.jar:$C/classes:$C/res" com.oracle.graal.pointsto.standalone.PointsToAnalyzer -o $C/analyzer "${EX[@]}" \
  -H:+UnlockExperimentalVMOptions -H:+RuntimeClassLoading -H:+GraalJITCompileAtRuntime -H:+AllowJRTFileSystem \
  "-H:Preserve=module=java.base" "-H:JITPreserveBytecodesForRuntime=$PRESERVE_BC" -H:SelfHostedBuilderPackages=com.oracle.graal.pointsto,org.graalvm.nativeimage.hosted,com.oracle.svm.util,com.oracle.svm.shared.util,com.oracle.svm.shared.option,com.oracle.svm.core.annotate,com.oracle.svm.sdk.staging.hosted,org.graalvm.nativeimage.impl,com.oracle.svm.shared.singletons --initialize-at-run-time=com.oracle.graal.pointsto,com.oracle.svm.util.GuestAccess --initialize-at-build-time=com.oracle.graal.pointsto.nodes.AnalysisObjectCloneNode "-H:ServiceLoaderFeatureExcludeServiceProviders=$OPT_EXCLUDE" --features=cremavmaccess.CremaAnalyzerFeature "$@"
