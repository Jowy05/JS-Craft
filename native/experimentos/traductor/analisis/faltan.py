# Que partes del Java de escritorio usa un conjunto de jars y no existen en Android (android.jar).
import sys,os,zipfile,collections
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from clase import parse
aj=sys.argv[1]; jars=sys.argv[2:]
H={}
for n in (z:=zipfile.ZipFile(aj)).namelist():
    if n.endswith('.class'):
        c=parse(z.read(n)); H[c.name]=(c.sup,c.ifs,{(m[1],m[2]) for m in c.methods},{f[1] for f in c.fields})
def has(o,n,d,i):
    q=[o]; s=set()
    while q:
        x=q.pop()
        if x in s or x is None: continue
        s.add(x); h=H.get(x)
        if not h: return True   # jerarquia desconocida
        if (n,d) in h[2] if i==2 else n in h[3]: return True
        q+= [h[0]]+h[1]
    return False
J=('java/','javax/','jdk/','sun/','com/sun/')
allc=set(); per={}
for j in jars:
    z=zipfile.ZipFile(j)
    for n in z.namelist():
        if n.endswith('.class') and not n.startswith('META-INF/'):
            try: c=parse(z.read(n))
            except Exception: continue
            allc.add(c.name); per.setdefault(os.path.basename(j),[]).append(c)
mc=collections.defaultdict(set); mm=collections.defaultdict(set)
for j,cs in per.items():
    for c in cs:
        for x in c.crefs:
            if x.startswith(J) and x not in H and x not in allc: mc[x].add(j+':'+c.name)
        for r,i in [(r,2) for r in c.mrefs]+[(r,3) for r in c.frefs]:
            if r[0].startswith(J) and r[0] in H and not has(*r,i):
                if r[0].startswith('java/lang/invoke/') and r[1] in('invoke','invokeExact','get','set','compareAndSet','getAndAdd','getAcquire','setRelease','getVolatile','setVolatile','getOpaque','setOpaque','getAndSet','weakCompareAndSet','weakCompareAndSetPlain','weakCompareAndSetRelease','weakCompareAndSetAcquire','compareAndExchange','getAndAddAcquire','getAndAddRelease','getAndBitwiseOr','getAndBitwiseAnd','compareAndExchangeAcquire','compareAndExchangeRelease','getAndSetAcquire','getAndSetRelease'): continue
                mm[r].add(j+':'+c.name)
print('CLASES que faltan',len(mc))
for k,v in sorted(mc.items(),key=lambda a:-len(a[1])): print('  %-70s %3d  %s'%(k,len(v),', '.join(sorted(v)[:3])))
print('METODOS/CAMPOS que faltan',len(mm))
for k,v in sorted(mm.items(),key=lambda a:-len(a[1])): print('  %-90s %3d  %s'%('.'.join(k[:2])+k[2],len(v),', '.join(sorted(v)[:2])))
