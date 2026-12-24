# near.sh <tag>...: how close our interceptors got to the nearest enemy torpedo, from the physical event logs
for t in "$@"; do grep -H "NEAR" target/logs/$t/*.log | python -c "
import sys,re,collections
best={}
for l in sys.stdin:
    m=re.match(r'(\S+?\.log):\s*([\d.]+) NEAR (#\d+) to (#\d+): (\d+) m',l)
    if m:
        k=(m[1],m[3]); best[k]=min(best.get(k,9999),int(m[5]))
v=sorted(best.values()); n=len(v)
if n: print('$t',n,'booms; nearest torpedo <27m %d%% 27-50m %d%% >50m %d%% median %d'%(100*sum(x<27 for x in v)/n,100*sum(27<=x<50 for x in v)/n,100*sum(x>=50 for x in v)/n,v[n//2]))
"; done
