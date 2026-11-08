#!/usr/bin/env python3
"""Identifies the exact GraalVM build that a plug-in belongs to: its JDK modules and its builder.

usage: identity.py GRAALVM_HOME"""
import glob
import hashlib
import os
import sys


def identity(home):
    h = hashlib.sha256()
    files = [os.path.join(home, 'lib', 'modules')] + sorted(glob.glob(os.path.join(home, 'lib', 'svm', 'builder', '*.jar')))
    for path in files:
        h.update(os.path.basename(path).encode())
        with open(path, 'rb') as f:
            h.update(hashlib.file_digest(f, 'sha256').digest())
    return h.hexdigest()


def java_version(home):
    with open(os.path.join(home, 'release')) as f:
        for line in f:
            if line.startswith('JAVA_VERSION='):
                return line.split('=', 1)[1].strip().strip('"')
    return 'unknown'


if __name__ == '__main__':
    print(identity(os.path.realpath(sys.argv[1])))
    print(java_version(sys.argv[1]))
