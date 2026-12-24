# stuck.py <tag>...: games in which our sub lay still (|v| < 0.5) for more than 200 s on end
import re,glob,sys
for tag in sys.argv[1:]:
    n=0; tot=0
    for f in sorted(glob.glob('target/logs/%s/*.log'%tag)):
        t0=None; last=None; runs=[]; pos=None; st=''
        for l in open(f):
            m=re.match(r'\s*([\d.]+) STATUS A (.*)',l)
            if m: st=m[2].strip()
            m=re.match(r'\s*([\d.]+) A\((-?\d+),(-?\d+),(-?\d+) h\d+ v(-?[\d.]+) SL\d+ hp(\d+)',l)
            if not m: continue
            t=float(m[1])
            if t<60: continue
            if abs(float(m[5]))<0.5:
                if t0 is None: t0=t; pos=(m[2],m[3],m[4],m[6])
            else:
                if t0 is not None and t-t0>200: runs.append((int(t0),int(t-t0),pos,st))
                t0=None
            last=t
        if t0 is not None and last-t0>200: runs.append((int(t0),int(last-t0),pos,st))
        n+=1
        if runs: tot+=1; print(tag,f.split('/')[-1].split('\\')[-1],runs[:6])
    print(tag,n,'games,',tot,'with a long stop')
