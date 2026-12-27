# every ski line near our resorts, and each resort's own box
import json,pickle,math,collections
A=pickle.load(open('A.pkl','rb'))
S={i:a for i,a in A.items() if a['status']=='operating' and a['down'] and a['name']}
D={'novice':1,'easy':1,'intermediate':2,'advanced':3,'expert':4,'extreme':4,'freeride':5}
C=0.05;need=set()
for a in S.values():
    P=[c for k in('lifts','runs') for r in a[k] for c in r[3]] or [[a['lon'],a['lat']]]
    for c in P:need.add((int(c[0]//C),int(c[1]//C)))
need={(x+i,y+j) for x,y in need for i in(-1,0,1) for j in(-1,0,1)}
F=[];own=collections.defaultdict(list)
for fn in('lifts','runs'):
    for l in open(fn+'.geojson'):
        l=l.strip().rstrip(',')
        if not l.startswith('{"geometry'):continue
        i=l.index('[[');q=l[i:i+60].replace('[','').split(',')
        try:x,y=float(q[0]),float(q[1].rstrip(']'))
        except:continue
        if (int(x//C),int(y//C)) not in need:continue
        f=json.loads(l);p=f['properties'];g=f['geometry']
        if p.get('status','operating')!='operating':continue
        u=p.get('uses') or []
        if fn=='runs' and not('downhill' in u or 'connection' in u):continue
        if g['type']=='LineString':L=g['coordinates'];poly=0
        elif g['type']=='Polygon':L=g['coordinates'][0];poly=1
        else:continue
        ids=[s['properties']['id'] for s in p.get('skiAreas',[])]
        if fn=='lifts':
            t=p.get('liftType');o=p.get('oneway')
            d=2 if t in('gondola','cable_car','mixed_lift','funicular','railway') else (3 if o is False else 1) if t=='chair_lift' else 0
            k=1
        else:
            k=6 if poly else 0;d=D.get(p.get('difficulty') or '',0)
            if 'connection' in u and 'downhill' not in u:d=6
            if poly and d==6:continue
        n=len(F);F.append((k,d,(p.get('name') or '').strip(),L))
        for i in ids:own[i].append(n)
print(len(F),collections.Counter((f[0],f[1]) for f in F))
pickle.dump((S,F,dict(own)),open('F.pkl','wb'))
# extents
E=[]
for i,a in S.items():
    P=[c for n in own.get(i,[]) for c in F[n][3]] or [[a['lon'],a['lat']]]
    kx=111.32*math.cos(math.radians(a['lat']));w=(max(c[0] for c in P)-min(c[0] for c in P))*kx;h=(max(c[1] for c in P)-min(c[1] for c in P))*110.54
    E.append((max(w,h),a['name'],a['cc'][0],len([1 for n in own.get(i,[]) if F[n][0]==1])))
E.sort(reverse=True);print(E[:45]);print(sum(e[0]>12 for e in E),sum(e[0]>20 for e in E))
