# Que haria falta para un "Wine" puro (imitar Minecraft): cuantas piezas y cuantos mods se ganarian
import pickle,collections,sys,json,zipfile
sys.path.insert(0,'tools'); from clase import parse
# jerarquia real para saber en que clase esta declarado cada metodo
H={}
for j in('mc/server.jar','mc/client-26.4.1.jar'):
    z=zipfile.ZipFile(j)
    for n in z.namelist():
        if n.endswith('.class'):
            c=parse(z.read(n))
            if c and c.name not in H: H[c.name]=(c.sup,c.ifs,{(m[1],m[2]) for m in c.methods})
def dec(o,n,d):
    q=[o]; v=set()
    while q:
        x=q.pop(0)
        if x in v or x not in H: continue
        v.add(x); s,i,m=H[x]
        if (n,d) in m: return x
        q+= [s]+i
    return None
def patched(r): return any(k not in('Accessor','Invoker') for k in r['kinds'])
for l in('fabric','neoforge','forge'):
    rs=[r for r in pickle.load(open('out/%s.pkl'%l,'rb')) if 'err' not in r]; byid={}
    for r in rs:
        for i,x in enumerate(r['ids']):
            if x and (i==0 or x not in byid): byid[x]=r
    bypid={}
    sv=[r for r in rs if r['reach']>0 and r['env']!=['client'] and r['meta']['server']!='unsupported' and r['meta']['slug']!='fabric-api']
    def cierre(r):
        q=[r]; v={id(r):r}
        while q:
            for d in q.pop()['deps']:
                g=byid.get(d)
                if g and id(g) not in v and g['meta']['slug']!='fabric-api': v[id(g)]=g; q.append(g)
        return list(v.values())
    con=[r for r in sv if patched(r)]; lib=[r for r in sv if not patched(r) and any(patched(x) for x in cierre(r) if x is not r)]; lim=[r for r in sv if not patched(r) and r not in lib]
    print('==',l,'mods',len(rs),'| con parte de servidor',len(sv),'| parchean ellos',len(con),'| los parchea su biblioteca',len(lib),'| limpios',len(lim),'(%.0f%%)'%(100*len(lim)/len(sv)))
    need={}
    for r in sv:
        s=set()
        for x in cierre(r):
            for o,n,d in x['mc_m']:
                k=dec(o,n,d)
                if k and k.startswith('net/minecraft/'): s.add((k,n,d))
        need[r['meta']['slug']]=s
    allm=set().union(*need.values()); lm=set().union(*[need[r['meta']['slug']] for r in lim]) if lim else set()
    print('   metodos de Minecraft distintos que usan todos:',len(allm),'| solo los limpios:',len(lm))
    # curva: orden voraz por coste
    pend={r['meta']['slug']:need[r['meta']['slug']] for r in lim}; hecho=set(); curva=[]
    while pend:
        k=min(pend,key=lambda s:len(pend[s]-hecho)); hecho|=pend.pop(k); curva.append((len(hecho)))
    pts=[(i+1,c) for i,c in enumerate(curva) if (i+1) in(5,10,20,30,40,50,60,80,len(curva))]; print('   mods limpios que irian / metodos que habria que imitar:',pts)
    ptsinj=collections.Counter(); 
    for r in sv:
        for p in {(a,b.split('(')[0]) for a,b,c,d in r['injections']}: ptsinj[p]+=1
    print('   puntos de parche distintos',len(ptsinj),'usados por un solo mod',sum(v==1 for v in ptsinj.values()))
    print('   heredan de clases de Minecraft (contenido propio):',sum(bool(r['ext']) for r in sv),'| registran bloques/objetos:',sum(any(m[0] in('net/minecraft/core/Registry','net/minecraft/world/item/Items','net/minecraft/world/level/block/Blocks') and m[1].startswith('register') for m in r['mc_m']) for r in sv))
