#!/usr/bin/env zsh
set -e
G=$1; W=$2; DRY=$3
S=${0:A:h}
export JAVA_HOME=${TN_JAVA_HOME:-~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64}
MODULES=(jdk.graal.compiler jdk.graal.compiler.options org.graalvm.collections org.graalvm.word org.graalvm.nativeimage
         org.graalvm.truffle.compiler org.graalvm.nativeimage.libgraal)
[[ $W/jimage/.stamp -nt $G/lib/modules ]] || rm -rf $W/jimage
mkdir -p $W/jimage
pids=()
for m in $MODULES; do
  [[ -d $W/jimage/$m ]] || { (cd $W/jimage && $G/bin/jimage extract --include "regex:/$m/.*" --dir . $G/lib/modules) & pids+=($!) }
done
for p in $pids; do wait $p; done
touch $W/jimage/.stamp
rm -rf $W/jars $W/guestjars
python3 $S/shade.py --keep-native-image $W/jars $G/lib/svm/builder/*.jar ${MODULES/#/$W/jimage/} | tail -1
python3 $S/shade.py --keep-native-image $W/guestjars $G/lib/svm/{svm-guest,svm-jvmci-guest,library-support,svm-graalos-support}.jar | tail -1
python3 $S/verify.py $W/jars/*.jar $W/guestjars/*.jar | tail -4
$JAVA_HOME/bin/java $S/JdkExports.java $W/jars/*.jar $W/guestjars/*.jar > $W/jdkexports.txt
python3 $S/mkcmd.py $G $W $DRY | sed "s|^$G/bin/java|$JAVA_HOME/bin/java \$(cat $W/jdkexports.txt \| tr '\\\\n' ' ')|" > $W/cmd.txt
echo "command: $W/cmd.txt"
