#!/usr/bin/env zsh
W=$1; shift
D=${0:A:h:h:h:h}
export JAVA_HOME=${TN_OUTER_JAVA_HOME:-~/.mx/jdks/labsjdk-ce-latest-jvmci-25.7-b28_amd64}
MODS=()
for j in $W/jars/*.jar; do
  m=$($JAVA_HOME/bin/jar --describe-module --file $j | head -1 | sed 's/@.*//; s/ .*//')
  [[ $m == tn.* ]] && MODS+=($m)
done
PRESERVE=($(python3 - $W/jars/*.jar <<'PY'
import re, sys, zipfile
skip = re.compile(r'\.(hotspot|hostvmaccess|truffle)(\.|$)|^tn\.jdk\.graal\.compiler\.libgraal(\.|$)')
pkgs = set()
for j in sys.argv[1:]:
    for n in zipfile.ZipFile(j).namelist():
        if n.endswith('.class') and '/' in n and not n.startswith('META-INF/'):
            p = n.rsplit('/', 1)[0].replace('/', '.')
            if not skip.search(p):
                pkgs.add(p)
print(' '.join('-H:Preserve=package=' + p for p in sorted(pkgs)))
PY
))
OUTER=$W/outer-classes; rm -rf $OUTER; mkdir -p $OUTER
SVMCP=$(cd $D/substratevm && ~/mx/mx classpath SVM_FOREIGN 2>/dev/null | tail -1)
TNCP=${(j/:/)$(echo $W/jars/*.jar)}
EXPORTS=(${(f)"$(cat ${0:A:h:h}/exports.txt)"})
$JAVA_HOME/bin/javac -nowarn -d $OUTER -cp "$SVMCP:$TNCP" --add-modules jdk.internal.vm.ci \
  --add-exports jdk.internal.vm.ci/jdk.vm.ci.hotspot=ALL-UNNAMED --add-exports jdk.internal.vm.ci/jdk.vm.ci.runtime=ALL-UNNAMED \
  --add-exports jdk.internal.vm.ci/jdk.vm.ci.meta=ALL-UNNAMED --add-exports jdk.internal.vm.ci/jdk.vm.ci.code=ALL-UNNAMED \
  --add-exports jdk.internal.vm.ci/jdk.vm.ci.meta.annotation=ALL-UNNAMED --add-exports java.base/jdk.internal.misc=ALL-UNNAMED --add-exports java.base/jdk.internal.access=ALL-UNNAMED --add-exports java.base/jdk.internal.foreign.abi=ALL-UNNAMED \
  ${0:A:h:h}/src-tn/tncrema/*.java || exit 1
python3 ${0:A:h}/tnexports.py $JAVA_HOME $W/jars/*.jar > $W/tnexports.txt
TNEXPORTS=(${(f)"$(cat $W/tnexports.txt)"})
python3 ${0:A:h}/jdkrefs.py $W/jars/*.jar > $W/jdkclasses.txt
JDKMODULES=(java.base java.instrument java.logging java.management java.sql java.xml jdk.jfr jdk.management jdk.management.agent jdk.unsupported jdk.zipfs
            java.compiler java.datatransfer java.management.rmi java.naming java.prefs java.rmi java.security.jgss java.security.sasl java.smartcardio java.transaction.xa java.xml.crypto
            jdk.charsets jdk.crypto.cryptoki jdk.httpserver jdk.management.jfr jdk.naming.dns jdk.naming.rmi jdk.net jdk.security.auth jdk.security.jgss)
LOCALIZATION=(-H:+AddAllCharsets -H:+IncludeAllLocales
              -H:IgnorePreserveForClasses=java.util.ListResourceBundle,sun.util.resources.OpenListResourceBundle,sun.util.resources.ParallelListResourceBundle,sun.util.resources.TimeZoneNamesBundle,sun.util.resources.LocaleNamesBundle)
UNUSED_SERVICES=java.net.ContentHandlerFactory,sun.datatransfer.DesktopDatatransferService,java.util.spi.ToolProvider,javax.tools.JavaCompiler,javax.tools.DocumentationTool,javax.tools.Tool
SIZE=(-H:-PreserveIncludesJNI -H:PreserveArrayDimensions=0)
cd $W
rm -rf DUMP_LAMBDA_PROXY_CLASS_FILES DUMP_METHOD_HANDLE_INTERNALS DUMP_CLASS_FILES DUMP_MH_PROXY_CLASSFILES stringConcatClasses generated
exec ~/mx/mx -p $D/substratevm native-image -J-Djdk.invoke.LambdaMetafactory.dumpProxyClassFiles=true -J-Djdk.invoke.MethodHandle.dumpMethodHandleInternals=true \
  -J-Djdk.invoke.MethodHandle.dumpClassFiles=true -J-Djdk.invoke.MethodHandleProxies.dumpClassFiles=true -J-Djava.lang.invoke.StringConcatFactory.dump=true \
  -J--add-opens=java.base/java.lang.reflect=ALL-UNNAMED -J-Dtncrema.generated=$W/generated -J--add-opens=java.base/java.lang=ALL-UNNAMED -J-Dtncrema.jdkclasses=$W/jdkclasses.txt "-J-Dtncrema.completemodules=$JDKMODULES" -J-Dtncrema.describedservices=$UNUSED_SERVICES -cp $OUTER --features=tncrema.TnOuterFeature $EXPORTS $TNEXPORTS -H:+GraalJITCompileAtRuntime \
  --add-exports=jdk.internal.vm.ci/jdk.vm.ci.hotspot=ALL-UNNAMED --add-exports=jdk.internal.vm.ci/jdk.vm.ci.runtime=ALL-UNNAMED -p ${(j/:/)$(echo $W/jars/*.jar)} --add-modules ${(j/,/)MODS} \
  $(cat $W/jdkexports.txt) \
  $(python3 -c "import shlex,sys; print(' '.join(t for t in shlex.split(open(sys.argv[1]).read()) if t.startswith(('--add-exports=', '--add-opens=', '--add-reads='))))" $W/cmd.txt) \
  --exclude-config "^$W/jars/" 'META-INF/native-image/.*' \
  -H:+UnlockExperimentalVMOptions -H:+RuntimeClassLoading -H:+AllowJRTFileSystem -H:MaxMetaspaceSize=134217728 \
  "-H:ServiceLoaderFeatureExcludeServices=jdk.vm.ci.services.JVMCIServiceLocator,jdk.vm.ci.hotspot.HotSpotJVMCIBackendFactory,jdk.vm.ci.services.JVMCIPermission,jdk.graal.compiler.options.OptionDescriptors,$UNUSED_SERVICES" \
  $SIZE $LOCALIZATION \
  -H:-AOTTrivialInline \
  $(for m in $JDKMODULES; do echo -H:Preserve=module=$m; done) \
  $PRESERVE -o $W/tnbuilder \
  tncrema.Main "$@"
