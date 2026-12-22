#!/usr/bin/env python3
"""Compiles the relocated builder (from build_shaded.py) into a native executable, WORKDIR/tnbuilder.

usage: build_native.py WORKDIR [NATIVE_IMAGE_OPTION...]
Environment: TN_OUTER_JAVA_HOME, the labsjdk of the outer build; MX, the mx command.
All options go to the outer native-image in an argument file (Windows limits command lines to 32k)."""
import glob
import os
import re
import shlex
import shutil
import subprocess
import sys
import zipfile

S = os.path.dirname(os.path.abspath(__file__))
SPIKE = os.path.dirname(S)
sys.path.insert(0, S)
from tnplatform import WINDOWS, default_jdk, mx_command, run, tool, write_argfile  # noqa: E402

SKIP = re.compile(r'\.(hotspot|hostvmaccess|truffle)(\.|$)|^tn\.jdk\.graal\.compiler\.libgraal(\.|$)')
JDKMODULES = ['java.base', 'java.instrument', 'java.logging', 'java.management', 'java.sql', 'java.xml', 'jdk.jfr', 'jdk.management',
              'jdk.management.agent', 'jdk.unsupported', 'jdk.zipfs',
              'java.compiler', 'java.datatransfer', 'java.management.rmi', 'java.naming', 'java.prefs', 'java.rmi', 'java.security.jgss',
              'java.security.sasl', 'java.smartcardio', 'java.transaction.xa', 'java.xml.crypto',
              'jdk.charsets', 'jdk.crypto.cryptoki', 'jdk.httpserver', 'jdk.management.jfr', 'jdk.naming.dns', 'jdk.naming.rmi', 'jdk.net',
              'jdk.security.auth', 'jdk.security.jgss']
if WINDOWS:
    # Windows-only (SunMSCAPI provider). A partly included module leaves static fields such as CKeyStore.debug without values.
    JDKMODULES.append('jdk.crypto.mscapi')
LOCALIZATION = ['-H:+AddAllCharsets', '-H:+IncludeAllLocales',
                '-H:IgnorePreserveForClasses=java.util.ListResourceBundle,sun.util.resources.OpenListResourceBundle,'
                'sun.util.resources.ParallelListResourceBundle,sun.util.resources.TimeZoneNamesBundle,sun.util.resources.LocaleNamesBundle']
UNUSED_SERVICES = 'java.net.ContentHandlerFactory,sun.datatransfer.DesktopDatatransferService,java.util.spi.ToolProvider,javax.tools.JavaCompiler,javax.tools.DocumentationTool,javax.tools.Tool'
SIZE = ['-H:-PreserveIncludesJNI', '-H:PreserveArrayDimensions=0']
JVMCI_EXPORTS = ['jdk.vm.ci.hotspot', 'jdk.vm.ci.runtime', 'jdk.vm.ci.meta', 'jdk.vm.ci.code', 'jdk.vm.ci.meta.annotation']


def lines(path):
    with open(path, encoding='utf-8') as f:
        return [line.strip() for line in f if line.strip()]


def module_name(java_home, jar):
    out = subprocess.run([tool(java_home, 'jar'), '--describe-module', '--file', jar], capture_output=True, text=True).stdout.splitlines()
    return re.sub(r'[@ ].*', '', out[0]) if out else ''


def preserved_packages(jars):
    pkgs = set()
    for j in jars:
        with zipfile.ZipFile(j) as z:
            for n in z.namelist():
                if n.endswith('.class') and '/' in n and not n.startswith('META-INF/'):
                    p = n.rsplit('/', 1)[0].replace('/', '.')
                    if not SKIP.search(p):
                        pkgs.add(p)
    return ['-H:Preserve=package=' + p for p in sorted(pkgs)]


def main():
    W = os.path.abspath(sys.argv[1])
    extra = sys.argv[2:]
    repo = os.path.dirname(os.path.dirname(SPIKE))
    java_home = os.environ.get('TN_OUTER_JAVA_HOME') or default_jdk()
    env = {**os.environ, 'JAVA_HOME': java_home}
    jars = sorted(glob.glob(os.path.join(W, 'jars', '*.jar')))
    mods = [m for m in (module_name(java_home, j) for j in jars) if m.startswith('tn.')]

    outer = os.path.join(W, 'outer-classes')
    shutil.rmtree(outer, ignore_errors=True)
    os.makedirs(outer)
    mx = mx_command()
    svmcp = run(mx + ['classpath', 'SVM_FOREIGN'], cwd=os.path.join(repo, 'substratevm'), env=env, stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL, text=True).stdout.strip().splitlines()[-1]
    javac = [tool(java_home, 'javac'), '-nowarn', '-d', outer, '-cp', os.pathsep.join([svmcp] + jars), '--add-modules', 'jdk.internal.vm.ci']
    for p in JVMCI_EXPORTS:
        javac += ['--add-exports', f'jdk.internal.vm.ci/{p}=ALL-UNNAMED']
    for p in ('jdk.internal.misc', 'jdk.internal.access', 'jdk.internal.foreign.abi'):
        javac += ['--add-exports', f'java.base/{p}=ALL-UNNAMED']
    sources = sorted(glob.glob(os.path.join(SPIKE, 'src-tn', 'tncrema', '*.java')))
    javac_args = os.path.join(W, 'javac.args')
    write_argfile(javac_args, javac[1:] + sources)
    run([javac[0], '@' + javac_args])

    tnexports = run([sys.executable, os.path.join(S, 'tnexports.py'), java_home] + jars, stdout=subprocess.PIPE, text=True).stdout
    with open(os.path.join(W, 'tnexports.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(tnexports)
    jdkclasses = run([sys.executable, os.path.join(S, 'jdkrefs.py')] + jars, stdout=subprocess.PIPE, text=True).stdout
    with open(os.path.join(W, 'jdkclasses.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(jdkclasses)

    with open(os.path.join(W, 'cmd.txt'), encoding='utf-8') as f:
        cmd_exports = [t for t in shlex.split(f.read()) if t.startswith(('--add-exports=', '--add-opens=', '--add-reads='))]
    module_options = list(dict.fromkeys(lines(os.path.join(W, 'jdkexports.txt')) + cmd_exports))

    for d in ('DUMP_LAMBDA_PROXY_CLASS_FILES', 'DUMP_METHOD_HANDLE_INTERNALS', 'DUMP_CLASS_FILES', 'DUMP_MH_PROXY_CLASSFILES', 'stringConcatClasses', 'generated'):
        shutil.rmtree(os.path.join(W, d), ignore_errors=True)
    args = ['-J-Djdk.invoke.LambdaMetafactory.dumpProxyClassFiles=true', '-J-Djdk.invoke.MethodHandle.dumpMethodHandleInternals=true',
            '-J-Djdk.invoke.MethodHandle.dumpClassFiles=true', '-J-Djdk.invoke.MethodHandleProxies.dumpClassFiles=true',
            '-J-Djava.lang.invoke.StringConcatFactory.dump=true',
            '-J--add-opens=java.base/java.lang.reflect=ALL-UNNAMED', '-J-Dtncrema.generated=' + os.path.join(W, 'generated'),
            '-J--add-opens=org.graalvm.nativeimage.builder/com.oracle.svm.hosted.ameta=ALL-UNNAMED',
            '-J--add-opens=java.base/java.lang=ALL-UNNAMED', '-J-Dtncrema.jdkclasses=' + os.path.join(W, 'jdkclasses.txt'),
            '-J-Dtncrema.completemodules=' + ' '.join(JDKMODULES), '-J-Dtncrema.describedservices=' + UNUSED_SERVICES,
            '-cp', outer, '--features=tncrema.TnOuterFeature']
    args += lines(os.path.join(SPIKE, 'exports.txt')) + tnexports.split()
    args += ['-H:+GraalJITCompileAtRuntime',
             '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.hotspot=ALL-UNNAMED', '--add-exports=jdk.internal.vm.ci/jdk.vm.ci.runtime=ALL-UNNAMED',
             '-p', os.pathsep.join(jars), '--add-modules', ','.join(mods)]
    args += module_options
    args += ['--exclude-config', '^' + re.escape(os.path.join(W, 'jars') + os.sep), 'META-INF/native-image/.*',
             '-H:+UnlockExperimentalVMOptions', '-H:+RuntimeClassLoading', '-H:+AllowJRTFileSystem', '-H:MaxMetaspaceSize=134217728',
             '-H:ServiceLoaderFeatureExcludeServices=jdk.vm.ci.services.JVMCIServiceLocator,jdk.vm.ci.hotspot.HotSpotJVMCIBackendFactory,'
             'jdk.vm.ci.services.JVMCIPermission,jdk.graal.compiler.options.OptionDescriptors,' + UNUSED_SERVICES]
    args += SIZE + LOCALIZATION + ['-H:-AOTTrivialInline'] + ['-H:Preserve=module=' + m for m in JDKMODULES]
    args += preserved_packages(jars) + ['-o', os.path.join(W, 'tnbuilder'), 'tncrema.Main'] + extra
    argfile = os.path.join(W, 'native-image.args')
    write_argfile(argfile, args)
    sys.stdout.flush()
    code = subprocess.run(mx + ['-p', os.path.join(repo, 'substratevm'), 'native-image', '@' + argfile], cwd=W, env=env).returncode
    sys.exit(code)


if __name__ == '__main__':
    main()
