# duel.py <tag>...: per game, who shot at the enemy first, from what range and angle, and what those shots did
import re,glob,sys,collections
for tag in sys.argv[1:]:
    stat=collections.Counter(); rows=[]
    for f in sorted(glob.glob('target/logs/%s/*.log'%tag)):
        T=[];res=None
        for l in open(f):
            m=re.match(r'TORP (\w) #(\d+) t=(\d+) range=(\d+) aspect=(\d+) offbow=(\d+) vOwn=(-?[\d.]+) vTgt=(-?[\d.]+) closest=([\d.]+) dmg=(\d+)',l)
            if m: T.append((int(m[3]),m[1],int(m[4]),int(m[5]),int(m[6]),float(m[7]),float(m[8]),float(m[9]),int(m[10])))
            if l.startswith('RESULT'): res=l.split()[1:3]
        # attack shots leave roughly towards the target, interceptors do not matter here
        A=[t for t in T if t[4]<70]
        hit={s:[t for t in A if t[1]==s and t[8]>100] for s in 'AB'}
        rows.append((f[-12:-4],'/'.join(res),A[:1],hit['A'][:1],hit['B'][:1]))
        for s in 'AB':
            for t in A:
                if t[1]==s:
                    b=min(3500,t[2]//500*500); stat[(s,b,'n')]+=1; stat[(s,b,'hit')]+=t[8]>100
    print(tag)
    for s in 'AB': print('  ',s,' '.join('%dm:%d/%d'%(b,stat[(s,b,'hit')],stat[(s,b,'n')]) for b in range(0,4000,500)))
    for r in rows:
        if '-v' in sys.argv or True:
            g=lambda x: '%s@%d r%d asp%d v%.0f/%.0f'%(x[0][1],x[0][0],x[0][2],x[0][3],x[0][5],x[0][6]) if x else '-'
            print('   ',r[0],r[1].ljust(14),'first',g(r[2]).ljust(30),'| A hit',g(r[3]).ljust(30),'| B hit',g(r[4]))
