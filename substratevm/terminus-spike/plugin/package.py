#!/usr/bin/env python3
"""Packages the native builder from WORKDIR (build_native.py) as a plug-in in OUTDIR.

usage: package.py GRAALVM_HOME WORKDIR OUTDIR [G1_LIBRARY_DIR]"""
import fnmatch
import glob
import os
import re
import shutil
import subprocess
import sys

P = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(P), 'shade'))
sys.path.insert(0, P)
from tnplatform import WINDOWS, exe, platform_dir, shared_library_pattern  # noqa: E402
from identity import identity, java_version  # noqa: E402


def fail(message):
    sys.exit(message)


def copy(src, dst):
    """Copies a file or directory, following symbolic links (like cp -rL)."""
    if os.path.isdir(src):
        shutil.copytree(src, dst, dirs_exist_ok=True)
    else:
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.copy2(src, dst)


def main():
    G, W, O = (os.path.abspath(a) for a in sys.argv[1:4])
    g1 = os.path.abspath(sys.argv[4]) if len(sys.argv) > 4 else None
    builder = exe(os.path.join(W, 'tnbuilder'))
    if os.path.exists(O):
        fail(f'{O} already exists')
    if not os.path.exists(builder) or not os.path.isdir(os.path.join(W, 'generated')):
        fail(f'No finished native builder in {W}')
    if os.path.getmtime(builder) <= os.path.getmtime(os.path.join(W, 'cmd.txt')):
        fail(f'{builder} is older than the relocated jars: run build_native.py')
    with open(os.path.join(G, 'release'), encoding='utf-8') as f:
        if 'IMPLEMENTOR="GraalVM Community"' not in f.read().splitlines():
            fail(f'{G} is not a GraalVM Community build: its JDK is not packaged')

    os.makedirs(os.path.join(O, 'bin'))
    os.makedirs(os.path.join(O, 'lib'))
    copy(builder, os.path.join(O, 'bin', os.path.basename(builder)))
    # The -XX options of the builder depend on its garbage collector (GCTimeRatio exists only with G1):
    # the launcher passes on only the driver's options that are in this list.
    printed = subprocess.run([builder, '-XX:PrintFlags='], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=True).stdout
    names = sorted(set(re.findall(r'^\s*-XX:[^A-Za-z0-9_\s]*([A-Za-z0-9_]+)', printed.decode('utf-8', 'replace'), re.MULTILINE)))
    if not names:
        fail(f'{builder} -XX:PrintFlags= printed no options')
    with open(os.path.join(O, 'bin', 'tnbuilder.flags'), 'w', encoding='utf-8', newline='\n') as f:
        f.write('\n'.join(names) + '\n')
    for library in glob.glob(os.path.join(W, shared_library_pattern())):
        copy(library, os.path.join(O, 'bin', os.path.basename(library)))
    for d in ('jars', 'guestjars', 'generated'):
        copy(os.path.join(W, d), os.path.join(O, d))
    copy(os.path.join(G, 'lib', 'svm', 'clibraries'), os.path.join(O, 'clibraries'))

    # The JDK of the programs: the one the builder was compiled with (see README.md).
    jdk = os.path.join(O, 'jdk')
    for name in ('release', 'conf', 'legal', 'include'):
        copy(os.path.join(G, name), os.path.join(jdk, name))
    for name in ('modules', 'static', 'security'):
        src = os.path.join(G, 'lib', name)
        if not os.path.exists(src):
            fail(f'{src} is missing')
        copy(src, os.path.join(jdk, 'lib', name))
    # The data files next to them, which differ by platform: tzdb.dat, the font properties, and on
    # Windows tzmappings (read by TimeZoneFeature). Sources and javac's ct.sym are not needed.
    for name in sorted(os.listdir(os.path.join(G, 'lib'))):
        src = os.path.join(G, 'lib', name)
        if os.path.isfile(src) and name not in ('modules', 'src.zip', 'ct.sym') and not fnmatch.fnmatch(name, shared_library_pattern()):
            copy(src, os.path.join(jdk, 'lib', name))
    # The JDK's own shared libraries: lib/*.so on Linux, bin/*.dll on Windows.
    native = 'bin' if WINDOWS else 'lib'
    for library in glob.glob(os.path.join(G, native, shared_library_pattern())):
        copy(library, os.path.join(jdk, native, os.path.basename(library)))
    if os.path.isdir(os.path.join(G, 'lib', 'svm', 'debug')):
        copy(os.path.join(G, 'lib', 'svm', 'debug'), os.path.join(jdk, 'lib', 'svm', 'debug'))
    if g1:
        copy(g1, os.path.join(O, 'clibraries', platform_dir()))

    for name in ('native-image-crema', 'native-image-crema.cmd', 'README.md'):
        copy(os.path.join(P, name), os.path.join(O, name))
    for name in (os.path.join(P, 'identity.py'), os.path.join(P, '..', 'shade', 'shade.py'), os.path.join(P, '..', 'shade', 'tnplatform.py'),
                 os.path.join(P, '..', 'shade', 'StripProvides.java')):
        copy(name, os.path.join(O, 'lib', os.path.basename(name)))
    if not WINDOWS:
        os.chmod(os.path.join(O, 'native-image-crema'), 0o755)
    with open(os.path.join(O, 'graalvm.txt'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(f'{G}\n{identity(G)}\n{java_version(G)}\n')
    size = sum(os.path.getsize(os.path.join(r, f)) for r, _, fs in os.walk(O) for f in fs)
    print(f'plug-in: {O} ({size / (1 << 20):.0f} MiB)')


if __name__ == '__main__':
    main()
