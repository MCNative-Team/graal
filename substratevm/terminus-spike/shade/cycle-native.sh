#!/usr/bin/env zsh
W=$1; H=$2
S=${0:A:h}; D=${0:A:h:h:h:h}
G=$D/sdk/mxbuild/linux-amd64/GRAALVM_9AF3634DB2_JAVA25/graalvm-9af3634db2-java25-25.7.0-dev
if [[ $3 != skip-build ]]; then
  (cd $D/substratevm && JAVA_HOME=~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64 ~/mx/mx build --build-logs=silent > $W/mxbuild.log 2>&1) || { echo BUILD FAILED; grep -A3 error: $W/mxbuild.log | head -20; exit 1; }
  unset JAVA_HOME; TN_JAVA_HOME=$G $S/build-shaded.sh $G $W $H/dry.txt | tail -1
fi
(cd $W && python3 $S/../peakrss.py $W/native-build.log $S/build-native.sh $W) | tail -1
grep -q "^Finished generating" $W/native-build.log || { grep -n "^Error\|^> " $W/native-build.log | head -5 | cut -c1-250; exit 1; }
python3 $S/mkrun.py $W/cmd.txt $W/tnbuilder -Djava.home=$G > $W/run.txt
cd $H && rm -f hello
(eval "$(cat $W/run.txt)") > $W/native-run.log 2>&1; echo run exit=$?
grep -n "^\[[0-9]/8\]\|Error\|Exception\|Finished" $W/native-run.log | head -12 | cut -c1-250
[[ -x hello ]] && ./hello
