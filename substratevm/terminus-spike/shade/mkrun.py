#!/usr/bin/env python3
"""Turns the relocated builder's java command (cmd.txt, from build-shaded.sh) into a command for
the native relocated builder: system properties and builder arguments, no JVM options.

usage: mkrun.py CMD_TXT EXECUTABLE [EXTRA_PROPERTY...]"""
import os
import shlex
import sys

cmd, exe = open(sys.argv[1]).read(), sys.argv[2]
toks = shlex.split(cmd[cmd.index(' -XX:'):])
out = [exe] + sys.argv[3:]
i = 0
while i < len(toks):
    t = toks[i]
    if t in ('--module', '-m'):
        out += toks[i + 2:]
        out.append('-H:CheckBootModuleDependencies@driver=0')
        jars = os.path.join(os.path.dirname(os.path.abspath(sys.argv[1])), 'jars')
        paths = [os.path.join(jars, j) for j in sorted(os.listdir(jars))]
        paths.append(os.path.join(os.path.dirname(jars), 'generated'))
        for flag in ('-imagemp', '-imagecp'):
            if flag in toks:
                paths += toks[toks.index(flag) + 1].split(os.pathsep)
        out.insert(1, '-Dtncrema.classpath=' + os.pathsep.join(paths))
        out.insert(1, '-Djdk.module.path=' + os.pathsep.join(os.path.join(jars, j) for j in sorted(os.listdir(jars))))
        break
    if t in ('--module-path', '-p', '--add-modules', '-cp', '--class-path'):
        i += 2
        continue
    if t.startswith('-D') and not t.startswith('-Djava.system.class.loader='):
        out.append(t)
    i += 1
print(' '.join(shlex.quote(t) for t in out))
