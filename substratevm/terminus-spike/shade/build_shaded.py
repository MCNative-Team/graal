#!/usr/bin/env python3
"""Relocates the builder of a GraalVM under the "tn" prefix and writes the relocated builder's command.

usage: build_shaded.py GRAALVM_HOME WORKDIR DRYRUN_OUTPUT
Environment: TN_JAVA_HOME, the JDK that runs the helper Java programs (default: the GraalVM's labsjdk)."""
import concurrent.futures
import glob
import os
import shlex
import shutil
import subprocess
import sys

S = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, S)
from tnplatform import default_jdk, run, tool  # noqa: E402
import mkcmd  # noqa: E402

MODULES = ['jdk.graal.compiler', 'jdk.graal.compiler.options', 'org.graalvm.collections', 'org.graalvm.word', 'org.graalvm.nativeimage',
           'org.graalvm.truffle.compiler', 'org.graalvm.nativeimage.libgraal']


def tail(text, lines):
    return '\n'.join(text.rstrip('\n').splitlines()[-lines:])


def main():
    G, W, dry = (os.path.abspath(a) for a in sys.argv[1:4])
    java_home = os.environ.get('TN_JAVA_HOME') or default_jdk()
    env = {**os.environ, 'JAVA_HOME': java_home}
    jimage = os.path.join(W, 'jimage')
    stamp = os.path.join(jimage, '.stamp')
    if not os.path.exists(stamp) or os.path.getmtime(stamp) <= os.path.getmtime(os.path.join(G, 'lib', 'modules')):
        shutil.rmtree(jimage, ignore_errors=True)
    os.makedirs(jimage, exist_ok=True)

    def extract(m):
        if not os.path.isdir(os.path.join(jimage, m)):
            run([tool(G, 'jimage'), 'extract', '--include', f'regex:/{m}/.*', '--dir', '.', os.path.join(G, 'lib', 'modules')], cwd=jimage)

    with concurrent.futures.ThreadPoolExecutor(len(MODULES)) as pool:
        list(pool.map(extract, MODULES))
    open(stamp, 'w').close()

    for d in ('jars', 'guestjars'):
        shutil.rmtree(os.path.join(W, d), ignore_errors=True)
    python = [sys.executable, '-u']
    builder = sorted(glob.glob(os.path.join(G, 'lib', 'svm', 'builder', '*.jar')))
    out = run(python + [os.path.join(S, 'shade.py'), '--keep-native-image', os.path.join(W, 'jars')] + builder + [os.path.join(jimage, m) for m in MODULES],
              env=env, stdout=subprocess.PIPE, text=True).stdout
    print(tail(out, 1))
    guest = [os.path.join(G, 'lib', 'svm', j + '.jar') for j in ('svm-guest', 'svm-jvmci-guest', 'library-support', 'svm-graalos-support')]
    out = run(python + [os.path.join(S, 'shade.py'), '--keep-native-image', os.path.join(W, 'guestjars')] + guest, env=env, stdout=subprocess.PIPE, text=True).stdout
    print(tail(out, 1))
    jars = sorted(glob.glob(os.path.join(W, 'jars', '*.jar'))) + sorted(glob.glob(os.path.join(W, 'guestjars', '*.jar')))
    out = run(python + [os.path.join(S, 'verify.py')] + jars, stdout=subprocess.PIPE, text=True).stdout
    print(tail(out, 4))
    exports = run([tool(java_home, 'java'), os.path.join(S, 'JdkExports.java')] + jars, stdout=subprocess.PIPE, text=True).stdout
    with open(os.path.join(W, 'jdkexports.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(exports)
    with open(dry, encoding='utf-8', errors='replace') as f:
        command = mkcmd.relocated_command(G, W, f.read())
    # The relocated builder runs on TN_JAVA_HOME with the JDK's qualified exports widened to the relocated modules.
    command = [tool(java_home, 'java')] + exports.split() + command[1:]
    with open(os.path.join(W, 'cmd.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(shlex.join(command) + '\n')
    print('command: ' + os.path.join(W, 'cmd.txt'))


if __name__ == '__main__':
    main()
