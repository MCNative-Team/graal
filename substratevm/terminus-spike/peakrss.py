import resource, subprocess, sys, time
t = time.time()
with open(sys.argv[1], 'w') as out:
    rc = subprocess.call(sys.argv[2:], stdout=out, stderr=subprocess.STDOUT)
r = resource.getrusage(resource.RUSAGE_CHILDREN)
print(f"exit={rc} wall={time.time()-t:.2f}s peakRSS={r.ru_maxrss/1024:.0f} MiB user={r.ru_utime:.1f}s sys={r.ru_stime:.1f}s")
sys.exit(rc)
