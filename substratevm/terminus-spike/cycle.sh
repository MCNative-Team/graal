#!/bin/zsh
C=${0:a:h}; export JAVA_HOME=~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64
N=$C/targets/hello/classes
if [[ "$1" == "svm" ]]; then
  (cd ${C:h:h}/substratevm && ~/mx/mx build --build-logs=silent > $C/mxbuild.log 2>&1) || { echo "mx build FAILED"; grep -A3 'error:' $C/mxbuild.log | head -20; exit 1; }
fi
mkdir -p $N && $JAVA_HOME/bin/javac -d $N $C/targets/hello/Hello.java || exit 1
$C/compile.sh 2>&1 | grep -v '^Note' | grep -A3 error && exit 1
timeout 2400 $C/build.sh > $C/build.log 2>&1 || { echo "image build FAILED"; grep -E '^Error' $C/build.log | sort -u | cut -c1-300 | head -8; grep -m1 -A16 'Object was reached by\|Parsing context' $C/build.log | head -18; exit 1; }
cd $C; timeout 900 ./analyzer -Djava.home=$JAVA_HOME -Dcom.oracle.graal.pointsto.standalone.vmaccess.name=crema -H:StandaloneAnalysisTargetAppCP=$N Hello > run.log 2>&1
echo "run exit=$?"; head -40 run.log | cut -c1-260
