#!/usr/bin/env python3
"""Reports names under the relocated roots that shade.py left unrelocated. usage: verify.py JAR..."""
import collections
import concurrent.futures
import os
import re
import sys
import zipfile

pat = re.compile(rb'(.{0,12})(?<!tn/)(?<!tn\.)(com/oracle/(?:svm|graal|objectfile|truffle)|org/graalvm|jdk/graal/compiler|'
                 rb'com\.oracle\.(?:svm|graal|objectfile|truffle)|org\.graalvm|jdk\.graal\.compiler)([./$;])')


def find(job):
    jar, names = job
    with zipfile.ZipFile(jar) as z:
        return [(m.group(1)[-3:], name, m.group(0)) for name in names for m in pat.finditer(z.read(name))]


def jobs():
    for jar in sys.argv[1:]:
        with zipfile.ZipFile(jar) as z:
            names = [n for n in z.namelist() if n.endswith('.class')]
        for i in range(0, len(names), 500):
            yield jar, names[i:i + 500]


if __name__ == '__main__':
    counts = collections.Counter()
    examples = {}
    with concurrent.futures.ProcessPoolExecutor(max_workers=min(8, os.cpu_count())) as pool:
        for found in pool.map(find, jobs()):
            for key, name, text in found:
                counts[key] += 1
                examples.setdefault(key, (name, text))
    for key, n in counts.most_common(20):
        print(n, key, examples[key])
    print('unrelocated candidates:', sum(counts.values()))
