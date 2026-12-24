# miss.sh <snapshot> <torp> <range> <seeds>: nearest-torpedo offsets of our interceptors on the duel bench ($JOPT applies)
. $(dirname $0)/env.sh
for s in $4; do ( run $1 Dodge $2 2 $3 $s | grep gone | sed 's/^/s'$s' /' ) & done | python -c "
import sys,re,statistics as st
d=[];z=[];a=[]
for l in sys.stdin:
    c=[tuple(map(int,m)) for m in re.findall(r'at (\d+) m \(along (-?\d+), dz (-?\d+)\)',l)]
    if c:
        b=min(c)
        if b[0]<70: d.append(b[0]);a.append(b[1]);z.append(b[2])
if d: print('$1 $2 $3',len(d),'miss med',st.median(d),'<27m %d%%'%(100*sum(x<27 for x in d)/len(d)),'along med',st.median(a),'sd %.0f'%st.pstdev(a),'dz med',st.median(z))
"
