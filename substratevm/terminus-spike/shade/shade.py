#!/usr/bin/env python3
"""Relocates the GraalVM classes of the image builder under the "tn" prefix.

A native-image-compiled builder must not share classes with the runtime of the image it is
compiled into: the outer build treats com.oracle.svm.core, org.graalvm.word, ... as its own
runtime (folds ImageSingletons, intrinsifies words, strips HOSTED_ONLY code), while the inner
builder needs their hosted behavior. Relocation gives the inner builder its own copy.

Every CONSTANT_Utf8 entry of every class file is rewritten, so class references, descriptors,
signatures, string constants (Class.forName names, property keys, resource paths), annotation
values and module descriptors (module, package and service names) move together. Resources
under a relocated root and META-INF/services files move as well. META-INF/native-image is
dropped unless --keep-native-image is given: it configures whatever build has the jar on its path
(the inner build reads it, the outer build must exclude it with --exclude-config).

usage: shade.py [--keep-native-image] OUTDIR INPUT...   (INPUT: a jar or an exploded module directory)
"""
import concurrent.futures
import os
import re
import struct
import subprocess
import sys
import tempfile
import zipfile

PREFIX = 'tn'
ROOTS = ['com/oracle/svm', 'com/oracle/graal', 'com/oracle/objectfile', 'com/oracle/truffle',
         'jdk/graal/compiler', 'org/graalvm']

_slash = b'|'.join(re.escape(r.encode()) for r in ROOTS)
_dot = b'|'.join(re.escape(r.replace('/', '.').encode()) for r in ROOTS)
_BOUNDARY = rb'(^/?|[^A-Za-z0-9_$./\-]|(?:^|[;()\[<>:^+*\-BCDFIJSZV])L)'
AUTOMATIC_MODULES = ['svm.graalos.support']
AUTOMATIC_RE = re.compile(rb'(?<![A-Za-z0-9_.])(' + b'|'.join(re.escape(m.encode()) for m in AUTOMATIC_MODULES) + rb')(?![A-Za-z0-9_])')
SLASH_RE = re.compile(_BOUNDARY + rb'(' + _slash + rb')(?=[/$;]|$)')
DOT_RE = re.compile(_BOUNDARY + rb'(' + _dot + rb')(?=[.$]|$)')


def relocate(b):
    if b'oracle' not in b and b'graal' not in b:
        return b
    b = AUTOMATIC_RE.sub(PREFIX.encode() + rb'.\1', b)
    b = SLASH_RE.sub(lambda m: m.group(1) + PREFIX.encode() + b'/' + m.group(2), b)
    return DOT_RE.sub(lambda m: m.group(1) + PREFIX.encode() + b'.' + m.group(2), b)


assert all('oracle' in r or 'graal' in r for r in ROOTS + AUTOMATIC_MODULES)


def relocate_str(s):
    return relocate(s.encode()).decode()


SIZES = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}


def relocate_class(data):
    assert data[:4] == b'\xca\xfe\xba\xbe'
    count = struct.unpack_from('>H', data, 8)[0]
    out = [data[:10]]
    pos = 10
    i = 1
    while i < count:
        tag = data[pos]
        if tag == 1:
            length = struct.unpack_from('>H', data, pos + 1)[0]
            value = relocate(data[pos + 3:pos + 3 + length])
            if len(value) > 0xFFFF:
                raise ValueError('constant too long')
            out.append(bytes([1]) + struct.pack('>H', len(value)) + value)
            pos += 3 + length
        else:
            size = SIZES[tag]
            out.append(data[pos:pos + 1 + size])
            pos += 1 + size
            if tag in (5, 6):
                i += 1
        i += 1
    out.append(data[pos:])
    return b''.join(out)


STRIPPED_PROVIDES = ['jdk.vm.ci.']


def strip_provides(data):
    with tempfile.NamedTemporaryFile(suffix='.class', delete=False) as f:
        f.write(data)
    try:
        java = os.path.join(os.environ['JAVA_HOME'], 'bin', 'java.exe' if os.name == 'nt' else 'java') if 'JAVA_HOME' in os.environ else 'java'
        subprocess.run([java, os.path.join(os.path.dirname(os.path.abspath(__file__)), 'StripProvides.java'), f.name] + STRIPPED_PROVIDES, check=True)
        with open(f.name, 'rb') as fh:
            return fh.read()
    finally:
        os.unlink(f.name)


def entries(path):
    if os.path.isdir(path):
        for root, _, files in os.walk(path):
            for f in files:
                full = os.path.join(root, f)
                with open(full, 'rb') as fh:
                    yield os.path.relpath(full, path).replace(os.sep, '/'), fh.read()
    else:
        with zipfile.ZipFile(path) as z:
            for info in z.infolist():
                if not info.is_dir():
                    yield info.filename, z.read(info)


def relocate_classes(datas):
    return [relocate_class(d) for d in datas]


def relocate_all_classes(pool, inputs):
    """Relocates all classes of the inputs in parallel: {entry name: relocated class file}."""
    names = [n for n, d in inputs if n.endswith('.class')]
    datas = [d for n, d in inputs if n.endswith('.class')]
    chunks = [datas[i:i + 200] for i in range(0, len(datas), 200)]
    return dict(zip(names, (d for c in pool.map(relocate_classes, chunks) for d in c)))


def shade(path, outdir, keep_native_image, pool):
    name = os.path.basename(os.path.normpath(path))
    if not name.endswith('.jar'):
        name += '.jar'
    target = os.path.join(outdir, name)
    classes = 0
    automatic = re.sub(r'[^A-Za-z0-9]+', '.', name[:-len('.jar')]).strip('.')
    inputs = list(entries(path))
    names = [e for e, _ in inputs]
    relocated = relocate_all_classes(pool, inputs)
    rename_automatic = 'module-info.class' not in names and automatic in AUTOMATIC_MODULES
    with zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED, compresslevel=1) as out:
        if rename_automatic and 'META-INF/MANIFEST.MF' not in names:
            out.writestr('META-INF/MANIFEST.MF', f'Manifest-Version: 1.0\r\nAutomatic-Module-Name: {PREFIX}.{automatic}\r\n\r\n')
        for entry, data in inputs:
            if entry == 'META-INF/MANIFEST.MF' and rename_automatic:
                data = data.rstrip(b'\r\n') + f'\r\nAutomatic-Module-Name: {PREFIX}.{automatic}\r\n\r\n'.encode()
                out.writestr(entry, data)
                continue
            if re.match(r'META-INF/[^/]+\.(SF|RSA|DSA)$', entry):
                continue
            if entry.startswith('META-INF/native-image/'):
                if keep_native_image:
                    out.writestr(entry, relocate(data))
                continue
            if entry.endswith('.class'):
                data = relocated[entry]
                if entry == 'module-info.class' and b'jdk/vm/ci/' in data:
                    data = strip_provides(data)
                classes += 1
            elif entry.startswith('META-INF/services/'):
                data = relocate(data)
            if entry.startswith('META-INF/services/'):
                entry = 'META-INF/services/' + relocate_str(entry[len('META-INF/services/'):])
            else:
                entry = relocate_str(entry)
            out.writestr(entry, data)
    return target, classes


def worker_pool():
    workers = min(8, os.cpu_count() or 1)
    try:
        return concurrent.futures.ProcessPoolExecutor(max_workers=workers)
    except OSError:
        return concurrent.futures.ThreadPoolExecutor(max_workers=workers)


def main():
    args = sys.argv[1:]
    keep_native_image = args[0] == '--keep-native-image'
    if keep_native_image:
        args = args[1:]
    outdir = args[0]
    os.makedirs(outdir, exist_ok=True)
    with worker_pool() as pool:
        for path in args[1:]:
            target, classes = shade(path, outdir, keep_native_image, pool)
            print(f'{classes:6} classes  {target}')


if __name__ == '__main__':
    main()
