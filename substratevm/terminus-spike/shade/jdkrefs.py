#!/usr/bin/env python3
"""Prints the JDK classes that the class files of the given jars reference (CONSTANT_Class entries
and descriptors), one binary name per line: the native relocated builder reads the static fields of
such classes reflectively (see tncrema.TnOuterFeature).

usage: jdkrefs.py JAR..."""
import re
import struct
import sys
import zipfile

JDK = re.compile(rb'L?((?:java|javax|jdk|sun|com/sun)/[A-Za-z0-9_/$]+)')
SKIP = (b'jdk/vm/ci/', b'jdk/graal/')
names = set()
for jar in sys.argv[1:]:
    with zipfile.ZipFile(jar) as z:
        for n in z.namelist():
            if not n.endswith('.class') or n.startswith('META-INF/') or n.endswith('module-info.class'):
                continue
            b = z.read(n)
            count = struct.unpack('>H', b[8:10])[0]
            i, pos = 1, 10
            utf8 = {}
            classes = []
            while i < count:
                tag = b[pos]
                if tag == 1:
                    ln = struct.unpack('>H', b[pos + 1:pos + 3])[0]
                    utf8[i] = b[pos + 3:pos + 3 + ln]
                    pos += 3 + ln
                elif tag == 7:
                    classes.append(struct.unpack('>H', b[pos + 1:pos + 3])[0])
                    pos += 3
                elif tag in (8, 16, 19, 20):
                    pos += 3
                elif tag == 15:
                    pos += 4
                elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
                    pos += 5
                elif tag in (5, 6):
                    pos += 9
                    i += 1
                else:
                    raise ValueError(f'{n}: tag {tag}')
                i += 1
            for c in classes:
                v = utf8[c].lstrip(b'[')
                m = JDK.fullmatch(v.rstrip(b';')) if not v.startswith(b'L') else JDK.fullmatch(v[:-1])
                if m and not m.group(1).startswith(SKIP):
                    names.add(m.group(1).decode().replace('/', '.'))
print('\n'.join(sorted(names)))
