import json,pickle
W={'JP','AU','IT','FR','US'};A={}
for l in open('ski_areas.geojson'):
    l=l.strip().rstrip(',')
    if not l.startswith('{"geometry'):continue
    f=json.loads(l);p=f['properties'];pl=[q for q in p.get('places',[]) if q['iso3166_1Alpha2'] in W]
    if not pl:continue
    g=f['geometry'];c=g['coordinates']
    while isinstance(c[0],list) and g['type']!='Point':
        c=c[0] if isinstance(c[0][0],list) else c
        if not isinstance(c[0][0],list):break
    cen=(p.get('viewportHint') or {}).get('center') or (c if g['type']=='Point' else [sum(x[0] for x in c)/len(c),sum(x[1] for x in c)/len(c)])
    A[p['id']]=dict(id=p['id'],name=p['name'],status=p['status'],down='downhill' in p['activities'],cc=[q['iso3166_1Alpha2'] for q in pl],region=(pl[0]['localized']['en'] or {}).get('region'),loc=(pl[0]['localized']['en'] or {}).get('locality'),lon=cen[0],lat=cen[1],st=p.get('statistics') or {},web=(p.get('websites') or [''])[0],lifts=[],runs=[])
n=0
for fn,k in(('lifts','lifts'),('runs','runs')):
    for l in open(fn+'.geojson'):
        l=l.strip().rstrip(',')
        if not l.startswith('{"geometry') or not any('"iso3166_1Alpha2":"%s"'%w in l for w in W):continue
        f=json.loads(l);p=f['properties'];ids=[s['properties']['id'] for s in p.get('skiAreas',[]) if s['properties']['id'] in A]
        if not ids or p.get('status','operating')!='operating' or (k=='runs' and 'downhill' not in p.get('uses',['downhill'])):continue
        g=f['geometry']
        if g['type']=='LineString':L=g['coordinates'];poly=0
        elif g['type']=='Polygon':L=g['coordinates'][0];poly=1
        else:continue
        r=(p.get('name') or '',p.get('difficulty') or p.get('liftType'),poly,L)
        for i in ids:A[i][k].append(r)
        n+=1
print(n,len(A));pickle.dump(A,open('A.pkl','wb'))
