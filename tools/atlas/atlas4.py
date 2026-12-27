import pickle,json,re,unicodedata,os,math,collections
S,F,own=pickle.load(open('F.pkl','rb'));B,G,bb=pickle.load(open('B.pkl','rb'));info=pickle.load(open('info.pkl','rb'))
O=json.load(open('rows.json'));CC={'JP':'Japan','AU':'Australia','IT':'Italy','FR':'France','US':'United States'}
# rows.py made the English names; join by nearest same place
used={};ix=collections.defaultdict(list)
for o in O:ix[(o[0],round(o[11],2),round(o[12],2))].append(o)
R=[];slugs=set();miss=0
C=lambda s:str(s or '').replace('|','/').strip()
for i,off,ln in info:
    a=S[i];c=CC[a['cc'][0]];best=None
    for dx in(-.01,0,.01):
        for dy in(-.01,0,.01):
            for o in ix.get((c,round(a['lat']+dx,2),round(a['lon']+dy,2)),[]):
                if id(o) in used:continue
                d=abs(o[11]-a['lat'])+abs(o[12]-a['lon'])
                if best is None or d<best[0]:best=(d,o)
    if not best:miss+=1;print('unmatched',a['name'],a['cc']);continue
    o=best[1];used[id(o)]=1
    s=re.sub('[^a-z0-9]+','-',unicodedata.normalize('NFKD',o[1]).encode('ascii','ignore').decode().lower()).strip('-')[:40] or 'resort'
    k=s;n=2
    while k in slugs:k=f'{s}-{n}';n+=1
    slugs.add(k);b=B[i];ids=own.get(i,[]);runs=sum(F[n][0]!=1 for n in ids);lifts=sum(F[n][0]==1 for n in ids)
    rich=o[10].split(':',1)[1].strip() if o[10].startswith('Built in:') else ''
    R.append([k,C(o[1]),C(o[2]) if o[2]!=o[1] else '',c,C(o[3]),'%.5f'%((b[1]+b[3])/2),'%.5f'%((b[0]+b[2])/2),'%.2f'%b[5],'%.2f'%b[4],str(runs),str(lifts),str(off),str(ln),rich,i])
R.sort(key=lambda r:-int(r[10]))
os.makedirs('/home/claude/Frostline-4.4/shared/assets',exist_ok=True)
open('/home/claude/Frostline-4.4/shared/assets/resorts.csv','w').write('\n'.join('|'.join(r[:14]) for r in R)+'\n')
import shutil;shutil.copy('atlas.bin','/home/claude/Frostline-4.4/shared/assets/atlas.bin')
# own lifts for the score
with open('own.txt','w') as f:
    for r in R:
        L=[F[n] for n in own.get(r[14],[]) if F[n][0]==1]
        f.write(r[0]+'\t'+'\t'.join('%.5f,%.5f,%.5f,%.5f,%s'%(l[3][0][1],l[3][0][0],l[3][-1][1],l[3][-1][0],1 if len(l[3][0])>2 and l[3][0][2]>l[3][-1][2] else 0) for l in L)+'\n')
print(len(R),miss,'no runs',sum(r[9]=='0' for r in R),'no lifts',sum(r[10]=='0' for r in R));pickle.dump(R,open('R4.pkl','wb'))
