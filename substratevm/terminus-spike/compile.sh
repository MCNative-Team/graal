#!/bin/zsh
C=${0:a:h}; export JAVA_HOME=~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64
cd ${C:h:h}/substratevm; CP=$(~/mx/mx classpath SVM 2>/dev/null | tail -1); CP2=$(~/mx/mx classpath STANDALONE_POINTSTO 2>/dev/null | tail -1)
cd $C; EXP=(); for p in jdk.vm.ci.meta jdk.vm.ci.meta.annotation jdk.vm.ci.code jdk.vm.ci.runtime; do EXP+=(--add-exports jdk.internal.vm.ci/$p=ALL-UNNAMED); done
EXP+=(--add-exports java.base/jdk.internal.misc=ALL-UNNAMED)
exec $JAVA_HOME/bin/javac -d classes -cp "$CP:$CP2" --add-modules jdk.internal.vm.ci "${EXP[@]}" src/cremavmaccess/*.java
