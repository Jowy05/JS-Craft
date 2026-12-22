# faltan_dex.py <todo.zip> <carpeta con los .jar del Java del movil> : funciones de Java que usa el paquete traducido y ese movil no tiene.
# Los .jar salen de: adb pull /apex/com.android.runtime/javalib (Android 10) o /apex/com.android.art/javalib (11+), y /system/framework/framework.jar
import sys,os,zipfile,struct,collections
class Dex:
    def __init__(s,b):
        s.b=b; u=lambda o:struct.unpack_from('<I',b,o)[0]; h=lambda o:struct.unpack_from('<H',b,o)[0]
        n=[u(56+8*i) for i in range(6)]; o=[u(60+8*i) for i in range(6)]
        S=[]
        for i in range(n[0]):
            p=u(o[0]+4*i); _,p=s.uleb(p); S.append(b[p:b.index(0,p)].decode('utf8','replace'))
        T=[S[u(o[1]+4*i)] for i in range(n[1])]
        tl=lambda p:[T[h(p+4+2*i)] for i in range(u(p))] if p else []
        P=['(%s)%s'%(''.join(tl(u(o[2]+12*i+8))),T[u(o[2]+12*i+4)]) for i in range(n[2])]
        s.F=[(T[h(o[3]+8*i)],S[u(o[3]+8*i+4)],T[h(o[3]+8*i+2)]) for i in range(n[3])]
        s.M=[(T[h(o[4]+8*i)],S[u(o[4]+8*i+4)],P[h(o[4]+8*i+2)]) for i in range(n[4])]
        s.C={}
        for i in range(n[5]):
            q=o[5]+32*i; c=T[u(q)]; sup=u(q+8); d=u(q+24); fs=set(); ms=set()
            if d:
                k=[]; p=d
                for _ in range(4): v,p=s.uleb(p); k.append(v)
                for j in (0,1):
                    x=0
                    for _ in range(k[j]): v,p=s.uleb(p); x+=v; _,p=s.uleb(p); fs.add(s.F[x][1])
                for j in (2,3):
                    x=0
                    for _ in range(k[j]): v,p=s.uleb(p); x+=v; _,p=s.uleb(p); _,p=s.uleb(p); ms.add(s.M[x][1:])
            s.C[c]=(T[sup] if sup!=0xffffffff else None,tl(u(q+12)),ms,fs)
    def uleb(s,p):
        r=k=0
        while True:
            x=s.b[p]; p+=1; r|=(x&127)<<k; k+=7
            if x<128: return r,p
def dexs(f): z=zipfile.ZipFile(f); return [Dex(z.read(n)) for n in z.namelist() if n.endswith('.dex')]
H={}
for f in sorted(os.listdir(sys.argv[2])):
    if f.endswith('.jar'):
        for d in dexs(os.path.join(sys.argv[2],f)): H.update(d.C)
def tiene(c,m,i):
    q=[c]; v=set()
    while q:
        x=q.pop()
        if x is None or x in v: continue
        v.add(x); h=H.get(x)
        if h is None: return True
        if m in h[i]: return True
        q+=[h[0]]+h[1]
    return False
J=('Ljava/','Ljavax/crypto','Ljavax/net','Ljavax/security'); cl=set(); mt=set()
propias=set(); D=dexs(sys.argv[1])
for d in D: propias|=set(d.C)
for d in D:
    for c,n,p in d.M:
        c0=c.lstrip('[')
        if not c0.startswith(J) or c0 in propias or c!=c0: continue
        if c not in H: cl.add(c)
        elif not tiene(c,(n,p),2): mt.add(c+'.'+n+p)
    for c,n,t in d.F:
        if c.startswith(J) and c not in propias:
            if c not in H: cl.add(c)
            elif not tiene(c,n,3): mt.add(c+'.'+n+' : '+t)
print(len(H),'clases en el movil'); print('CLASES QUE FALTAN',len(cl)); print(*sorted(cl),sep='\n'); print('FUNCIONES QUE FALTAN',len(mt)); print(*sorted(mt),sep='\n')
