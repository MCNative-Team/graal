import sys, shlex, os
sys.path.insert(0, '/home/fourr/graal/substratevm/terminus-spike/shade')
from shade import relocate_str
G, W, dry = sys.argv[1], sys.argv[2], sys.argv[3]
txt = open(dry).read().replace('\\\n', ' ')
toks = shlex.split(txt[txt.index(G + '/bin/java'):])
out = []
i = 0
while i < len(toks):
    t = toks[i]
    if t == '--module-path':
        out += [t, ':'.join(sorted(os.path.join(W, 'jars', f) for f in os.listdir(os.path.join(W, 'jars'))))]
        i += 2; continue
    if t == '-imagemp':
        out += [t, ':'.join(os.path.join(W, 'guestjars', os.path.basename(p)) for p in toks[i + 1].split(':'))]
        i += 2; continue
    if t == '--module':
        out += [t, '/'.join(relocate_str(x) for x in toks[i + 1].split('/'))]
        i += 2; continue
    if t == ']':
        i += 1; continue
    if t.startswith('-Dcom.oracle.svm.provided='):
        def shaded(p):
            for d in ('jars', 'guestjars'):
                if os.path.exists(os.path.join(W, d, os.path.basename(p))):
                    return os.path.join(W, d, os.path.basename(p))
            return p
        out.append('-Dtn.com.oracle.svm.provided=' + ':'.join(shaded(p) for p in t.split('=', 1)[1].split(':')))
        i += 1; continue
    if t.startswith('-keepalive'):
        i += 2; continue
    if t.startswith('--enable-native-access='):
        t = '--enable-native-access=' + ','.join(relocate_str(m) for m in t.split('=', 1)[1].split(','))
    elif t.startswith('-D'):
        t = '-D' + relocate_str(t[2:])
    elif not t.startswith('/'):
        t = relocate_str(t)
    out.append(t)
    i += 1
out[1:1] = ['--add-exports=tn.jdk.graal.compiler/tn.jdk.graal.compiler.hotspot=tn.jdk.graal.compiler.hostvmaccess']
print(' '.join(shlex.quote(t) for t in out))
