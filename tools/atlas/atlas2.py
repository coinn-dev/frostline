import pickle,math,struct,zlib,io,os,re,unicodedata,json,collections
import numpy as np,requests
from PIL import Image
from concurrent.futures import ThreadPoolExecutor
S,F,own=pickle.load(open('F.pkl','rb'));Z=12;os.makedirs('t',exist_ok=True)
def tx(lon):return (lon+180)/360*2**Z*256
def ty(lat):r=np.radians(lat);return (1-np.log(np.tan(r)+1/np.cos(r))/np.pi)/2*2**Z*256
G=collections.defaultdict(list);C=0.05
bb=[]
for n,f in enumerate(F):
    X=[c[0] for c in f[3]];Y=[c[1] for c in f[3]];b=(min(X),min(Y),max(X),max(Y));bb.append(b)
    for i in range(int(b[0]//C),int(b[2]//C)+1):
        for j in range(int(b[1]//C),int(b[3]//C)+1):G[i,j].append(n)
B={}
for i,a in S.items():
    P=np.array([c[:2] for n in own.get(i,[]) for c in F[n][3]] or [[a['lon'],a['lat']]])
    kx=111.32*math.cos(math.radians(a['lat']));lo,hi=P.min(0),P.max(0);mid=(lo+hi)/2;half=(hi-lo)/2*[kx,110.54]
    for k in(0,1):
        if half[k]>14:mid[k]=np.median(P[:,k]);half[k]=14
    half=np.maximum(half+.6,1.2);half=np.maximum(half,half.max()/2.5)
    d=half/[kx,110.54];B[i]=(mid[0]-d[0],mid[1]-d[1],mid[0]+d[0],mid[1]+d[1],half[0],half[1])
T=set()
for b in B.values():
    for x in range(int(tx(b[0])-1)//256,int(tx(b[2])+1)//256+1):
        for y in range(int(ty(b[3])-1)//256,int(ty(b[1])+1)//256+1):T.add((x,y))
print(len(B),'resorts',len(T),'tiles')
s=requests.Session();s.mount('https://',requests.adapters.HTTPAdapter(pool_maxsize=40))
def get(t):
    p=f't/{t[0]}_{t[1]}.png'
    if os.path.exists(p):return
    for k in range(5):
        try:
            r=s.get(f'https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{Z}/{t[0]}/{t[1]}.png',timeout=40)
            if r.status_code==200:open(p,'wb').write(r.content);return
        except Exception:pass
    print('missing',t)
with ThreadPoolExecutor(32) as e:list(e.map(get,T))
pickle.dump((B,dict(G),bb),open('B.pkl','wb'))
