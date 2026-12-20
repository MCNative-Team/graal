#!/usr/bin/env python3
"""Prints --add-exports options that export every package of the relocated modules to all of them:
the image builder widens module access at run time (Module.addExports), which does not change the
access that the outer build checked when compiling it.

usage: tnexports.py JAVA_HOME JAR..."""
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from tnplatform import tool  # noqa: E402

java_home, jars = sys.argv[1], sys.argv[2:]
modules = {}
for j in jars:
    out = subprocess.run([tool(java_home, 'jar'), '--describe-module', '--file', j], capture_output=True, text=True).stdout.splitlines()
    if not out or out[0].startswith('No module'):
        continue
    name = out[0].split('@')[0].split()[0]
    pkgs = [l.split()[1] for l in out[1:] if l.startswith(('exports ', 'qualified exports ', 'contains ', 'opens ', 'qualified opens '))]
    pkgs = [l.split()[2] if l.startswith('qualified') else l.split()[1] for l in out[1:] if l.split() and l.split()[0] in ('exports', 'contains', 'opens', 'qualified')]
    modules[name] = sorted(set(pkgs))
jdk_modules = subprocess.run([tool(java_home, 'java'), '--list-modules'], capture_output=True, text=True).stdout.split()
for jm in jdk_modules:
    jm = jm.split('@')[0]
    if not jm.startswith(('java.', 'jdk.')) or jm.startswith(('jdk.graal.', 'jdk.internal.vm.ci')):
        continue
    out = subprocess.run([tool(java_home, 'java'), '--describe-module', jm], capture_output=True, text=True).stdout.splitlines()
    for l in out:
        if l.startswith('contains ') or l.startswith('qualified exports '):
            pkg = l.split()[1] if l.startswith('contains ') else l.split()[2]
            print(f'--add-exports={jm}/{pkg}={",".join(sorted(modules))}')

targets = ','.join(sorted(modules))
for name, pkgs in sorted(modules.items()):
    for p in pkgs:
        print(f'--add-exports={name}/{p}={targets}')
        print(f'--add-exports={name}/{p}=ALL-UNNAMED')
