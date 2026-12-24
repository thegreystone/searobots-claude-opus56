# share.py <tag>...: how the sub spent its time, by status word, from the event logs
import re,glob,collections,sys
for tag in sys.argv[1:]:
    tot=collections.Counter(); n=ep=0; T=0
    for f in glob.glob('target/logs/%s/*.log'%tag):
        last=None;t0=t=0
        for l in open(f):
            m=re.match(r'\s*([\d.]+) (?:STATUS A (\S+))?',l)
            if not m: continue
            t=float(m[1])
            if m[2]:
                if last: tot[last]+=t-t0
                ep+=m[2]=='ASTERN' and last!='ASTERN'
                last=m[2];t0=t
        if last: tot[last]+=t-t0
        T+=t;n+=1
    print(tag,n,'games',int(T),'s; astern episodes',ep,{k:round(100*v/T,1) for k,v in tot.most_common(10)})
