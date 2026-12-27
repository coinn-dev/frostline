import pickle,math,struct,zlib,re,unicodedata,json,collections
import numpy as np
from PIL import Image
from functools import lru_cache
S,F,own=pickle.load(open('F.pkl','rb'));B,G,bb=pickle.load(open('B.pkl','rb'));Z=12;C=0.05
O=json.load(open('rows.json'))
@lru_cache(400)
def tile(x,y):
    try:a=np.asarray(Image.open(f't/{x}_{y}.png').convert('RGB')).astype(np.float32);return a[...,0]*256+a[...,1]+a[...,2]/256-32768
    except FileNotFoundError:return np.zeros((256,256),np.float32)
def elev(b,w,h):
    lon=np.linspace(b[0],b[2],w);lat=np.linspace(b[1],b[3],h)
    X=(lon+180)/360*2**Z*256-.5;r=np.radians(lat);Y=(1-np.log(np.tan(r)+1/np.cos(r))/np.pi)/2*2**Z*256-.5
    x0,x1=int(X.min())//256,int(X.max()+1)//256;y0,y1=int(Y.min())//256,int(Y.max()+1)//256
    M=np.vstack([np.hstack([tile(x,y) for x in range(x0,x1+1)]) for y in range(y0,y1+1)]);X=X-x0*256;Y=Y-y0*256
    i=np.clip(X.astype(int),0,M.shape[1]-2);j=np.clip(Y.astype(int),0,M.shape[0]-2);u=(X-i)[None];v=(Y-j)[:,None]
    return np.rint((M[np.ix_(j,i)]*(1-u)+M[np.ix_(j,i+1)]*u)*(1-v)+(M[np.ix_(j+1,i)]*(1-u)+M[np.ix_(j+1,i+1)]*u)*v).astype(int)
def dp(P,t):
    keep=np.zeros(len(P),bool);keep[0]=keep[-1]=1;st=[(0,len(P)-1)]
    while st:
        a,b=st.pop()
        if b-a<2:continue
        d=P[b]-P[a];n=np.hypot(*d);q=P[a+1:b]-P[a]
        e=np.abs(q[:,0]*d[1]-q[:,1]*d[0])/n if n>1e-6 else np.hypot(q[:,0],q[:,1])
        k=int(e.argmax())
        if e[k]>t:keep[a+1+k]=1;st+=[(a,a+1+k),(a+1+k,b)]
    return keep
def vi(o,n):
    while n>127:o.append(n&127|128);n>>=7
    o.append(n)
zz=lambda v:(v<<1)^(v>>63)
def lines(b):
    ids=set()
    for i in range(int(b[0]//C),int(b[2]//C)+1):
        for j in range(int(b[1]//C),int(b[3]//C)+1):ids.update(G.get((i,j),()))
    out=[];seen=set()
    for n in sorted(ids):
        q=bb[n]
        if q[2]<b[0] or q[0]>b[2] or q[3]<b[1] or q[1]>b[3]:continue
        k,d,name,L=F[n]
        cx,cy=(q[0]+q[2])/2,(q[1]+q[3])/2
        if not(b[0]<cx<b[2] and b[1]<cy<b[3]):continue
        out.append((k,d,name[:60],L))
    return out
def main():
    blob=bytearray();rows=[];slugs=set();byname=collections.defaultdict(list)
    for i,a in S.items():byname[(a['name'])].append(i)
    # rows.json order carries the matched columns; join by name and place
    key={(o[1],round(o[11],3),round(o[12],3)):o for o in O}
    import os
    info=[];sz=[]
    for i,a in S.items():
        b=B[i];w=int(np.clip(round(2000*b[4]/50),24,256));h=int(np.clip(round(2000*b[5]/50),24,256));e=elev(b,w,h)
        o=bytearray(struct.pack('>B4dHH',1,*b[:4],w,h))
        p=np.zeros((h+1,w+1),int);p[1:,1:]=e;res=p[1:,1:]-p[:-1,1:]-p[1:,:-1]+p[:-1,:-1]
        res[0,0]=e[0,0]
        res[0,1:]=e[0,1:]-e[0,:-1];res[1:,0]=e[1:,0]-e[:-1,0]
        for v in res.ravel().tolist():vi(o,zz(v))
        L=lines(b);kx=111320*math.cos(math.radians(a['lat']));vi(o,len(L));cnt=[0,0]
        for k,d,name,P in L:
            P=np.array([c[:2] for c in P]);P=P[dp(P*[kx,110540],2.5)]
            nm=name.encode();o.append(k<<4|d);vi(o,len(nm));o+=nm;vi(o,len(P))
            Q=np.rint((P-[b[0],b[1]])*1e5).astype(int);D=np.diff(Q,axis=0,prepend=[[0,0]])
            for x,y in D.tolist():vi(o,zz(x));vi(o,zz(y))
        z=zlib.compress(bytes(o),9)
        info.append((i,len(blob),len(z)));blob+=z;sz.append(len(z))
    open('atlas.bin','wb').write(blob);pickle.dump(info,open('info.pkl','wb'))
    print(len(blob)/1e6,'MB, median',np.median(sz),'largest',sorted(sz)[-8:])
main()
