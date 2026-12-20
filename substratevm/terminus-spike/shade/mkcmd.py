"""Turns the driver's builder command (from `native-image --verbose --dry-run`) into the command of the
relocated builder on HotSpot: relocated -D names, --module class part and provided jars.

usage: mkcmd.py GRAALVM_HOME WORKDIR DRYRUN_OUTPUT"""
import os
import shlex
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from shade import relocate_str  # noqa: E402
from tnplatform import driver_command, tool  # noqa: E402


def relocated_command(G, W, dry_text):
    toks = driver_command(dry_text, tool(G, 'java'))
    if toks is None:
        sys.exit('mkcmd.py: no builder command in the --dry-run output')
    out = []
    i = 0
    while i < len(toks):
        t = toks[i]
        if t == '--module-path':
            out += [t, os.pathsep.join(sorted(os.path.join(W, 'jars', f) for f in os.listdir(os.path.join(W, 'jars'))))]
            i += 2
            continue
        if t == '-imagemp':
            out += [t, os.pathsep.join(os.path.join(W, 'guestjars', os.path.basename(p)) for p in toks[i + 1].split(os.pathsep))]
            i += 2
            continue
        if t == '--module':
            out += [t, '/'.join(relocate_str(x) for x in toks[i + 1].split('/'))]
            i += 2
            continue
        if t.startswith('-Dcom.oracle.svm.provided='):
            def shaded(p):
                for d in ('jars', 'guestjars'):
                    if os.path.exists(os.path.join(W, d, os.path.basename(p))):
                        return os.path.join(W, d, os.path.basename(p))
                return p
            out.append('-Dtn.com.oracle.svm.provided=' + os.pathsep.join(shaded(p) for p in t.split('=', 1)[1].split(os.pathsep)))
            i += 1
            continue
        if t.startswith('-keepalive'):
            i += 2
            continue
        if t.startswith('--enable-native-access='):
            t = '--enable-native-access=' + ','.join(relocate_str(m) for m in t.split('=', 1)[1].split(','))
        elif t.startswith('-D'):
            t = '-D' + relocate_str(t[2:])
        elif not os.path.isabs(t):
            t = relocate_str(t)
        out.append(t)
        i += 1
    out[1:1] = ['--add-exports=tn.jdk.graal.compiler/tn.jdk.graal.compiler.hotspot=tn.jdk.graal.compiler.hostvmaccess']
    return out


if __name__ == '__main__':
    G, W, dry = sys.argv[1], sys.argv[2], sys.argv[3]
    with open(dry, encoding='utf-8', errors='replace') as f:
        print(shlex.join(relocated_command(G, W, f.read())))
