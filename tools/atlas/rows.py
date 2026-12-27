import pickle,re,math,csv,json,collections
A=pickle.load(open('A.pkl','rb'));R=pickle.load(open('R.pkl','rb'))
K=[l.strip().split('|') for l in open('/home/claude/Frostline-4.4/resorts/packs/index.txt') if l.strip()]
C={'JP':'Japan','AU':'Australia','IT':'Italy','FR':'France','US':'United States'}
lat=lambda s:sum(ord(c)<0x250 for c in s if c.isalpha())/max(1,sum(c.isalpha() for c in s))
def nm(n):
    parts=[x.strip() for x in re.split(r',(?![^(]*\))',n)];e=[x for x in parts if lat(x)>.9]
    if e:return e[0],', '.join(x for x in parts if x!=e[0] and lat(x)<=.9)
    m=re.match(r'^(.*?)\s*\((.*)\)$',n)
    if m:
        a,b=m.groups()
        if lat(a)>.6:return a,b
        if lat(b)>.6:return b,a
    return n,''
O=[]
for i,(x,y) in R.items():
    a=A[i];e,loc=nm(a['name']);st=a['st'];km=sum(v.get('lengthInKm',0) for v in ((st.get('runs') or {}).get('byActivity',{}).get('downhill',{}).get('byDifficulty',{})).values());hi,lo=st.get('maxElevation'),st.get('minElevation')
    best=min(K,key=lambda k:math.hypot((float(k[2])-a['lat'])*110.54,(float(k[3])-a['lon'])*111.32*math.cos(math.radians(a['lat']))))
    dy=abs(float(best[2])-a['lat'])*110.54;dx=abs(float(best[3])-a['lon'])*111.32*math.cos(math.radians(a['lat']))
    built=best[1] if dx<4.3 and dy<4.3 else ''
    m='Built in: '+built if built else 'Download in the app' if a['runs'] else 'No runs mapped yet'
    d='' if y is None else y;v='No data' if y is None else 'Great' if y>=90 else 'Good' if y>=70 else 'Patchy' if y>=40 else 'Poor'
    O.append([C[a['cc'][0]],e,loc,a['region'] or '',len(a['lifts']),len(a['runs']),round(km,1),round(hi-lo) if hi and lo else '',v,d,m,round(a['lat'],4),round(a['lon'],4)])
o=list(C.values());O.sort(key=lambda r:(o.index(r[0]),-r[6],r[1]));json.dump(O,open('rows.json','w'),ensure_ascii=False)
H=['Country','Resort','Local name','Region','Lifts','Runs','Run length (km)','Height difference (m)','Directions','Lifts that connect (%)','Frostline map','Latitude','Longitude']
csv.writer(open('resorts.csv','w')).writerows([H]+O)
for c in o:
    r=[x for x in O if x[0]==c];print(c,len(r),collections.Counter(x[8] for x in r),collections.Counter(x[10].split(':')[0] for x in r));print('   ',[x[1] for x in r[:6]])
print(len({(r[0],r[1]) for r in O}),len(O),[r[1:3] for r in O if r[10].startswith('Built')][:40]);print(max(len(r[1]) for r in O),sum(lat(r[1])<.6 for r in O))
print({k[1] for k in K}-{r[10][10:] for r in O if r[10].startswith('Built')})
