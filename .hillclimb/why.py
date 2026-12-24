# why.py <file>: for deaths listed by the instrumented duel bench, what kept us from shooting while a pursuer was in range
import re,collections,sys
c=collections.Counter(); g=collections.Counter(); allw=collections.Counter(); drop=collections.Counter(); n=0
for l in open(sys.argv[1]):
    n+=1; pre=l.split('HIT')[0]; shots=pre.count('*SHOT*')
    c['shots%d'%min(shots,3)]+=1
    w=collections.Counter(re.findall(r'(turning|tubes|noline|sigma|miss|doubt|gap|time|wall|GO)',re.sub(r'DROP\([^)]*\)','',pre)))
    allw.update(w)
    if shots==0: g[w.most_common(1)[0][0] if w else 'never in window']+=1
    for m in re.findall(r'DROP\(d\d+ ?([^)]*)\)',pre): drop[re.sub(r'\d+','',m)]+=1
print(n,'deaths',dict(c)); print('no shot, main reason',g.most_common()); print('all pings',allw.most_common()); print('stand dropped',drop.most_common())
