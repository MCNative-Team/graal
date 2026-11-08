#!/usr/bin/env zsh
set -e
P=${0:A:h}; G=${1:A}; W=${2:A}; O=${3:A}
[[ -e $O ]] && { echo "$O already exists"; exit 1; }
[[ -x $W/tnbuilder && -d $W/generated ]] || { echo "No finished native builder in $W"; exit 1; }
[[ $W/tnbuilder -nt $W/cmd.txt ]] || { echo "$W/tnbuilder is older than the relocated jars: run build-native.sh"; exit 1; }
mkdir -p $O/bin $O/lib
cp $W/tnbuilder $O/bin/
for so in $W/*.so(N); do cp $so $O/bin/; done
cp -r $W/jars $W/guestjars $W/generated $O/
cp -rL $G/lib/svm/clibraries $O/
grep -q '^IMPLEMENTOR="GraalVM Community"' $G/release || { echo "$G is not a GraalVM Community build: its JDK is not packaged"; exit 1; }
mkdir -p $O/jdk/lib
cp -rL $G/release $G/conf $G/legal $G/include $O/jdk/
cp -rL $G/lib/{modules,static,security,tzdb.dat,psfontj2d.properties,psfont.properties.ja} $G/lib/*.so $O/jdk/lib/
[[ -d $G/lib/svm/debug ]] && { mkdir -p $O/jdk/lib/svm; cp -rL $G/lib/svm/debug $O/jdk/lib/svm/; }
[[ -n $4 ]] && cp -r ${4:A}/. $O/clibraries/linux-amd64/
cp $P/native-image-crema $P/README.md $O/
cp $P/identity.py $P/../shade/shade.py $P/../shade/StripProvides.java $O/lib/
chmod +x $O/native-image-crema
{ echo $G; python3 $P/identity.py $G } > $O/graalvm.txt
echo "plug-in: $O ($(du -sh $O | cut -f1))"
