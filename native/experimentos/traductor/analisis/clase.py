# Lector minimo de ficheros .class: referencias, jerarquia, anotaciones de Mixin.
import struct
u1=lambda b,i:b[i]
def u2(b,i): return (b[i]<<8)|b[i+1]
def u4(b,i): return int.from_bytes(b[i:i+4],'big')
class C: __slots__=('name','sup','ifs','acc','ver','crefs','mrefs','frefs','methods','fields','anns','mix','strs','indy','size','innerclient')
MIXPK='Lorg/spongepowered/asm/mixin/'
def parse(b,want_members=False):
    if b[:4]!=b'\xca\xfe\xba\xbe': return None
    c=C(); c.ver=u2(b,6); c.size=len(b); n=u2(b,8); i=10; cp=[None]*n; k=1
    while k<n:
        t=b[i]
        if t==1:
            l=u2(b,i+1); cp[k]=(1,b[i+3:i+3+l]); i+=3+l
        elif t in(3,4): cp[k]=(t,b[i+1:i+5]); i+=5
        elif t in(5,6): cp[k]=(t,b[i+1:i+9]); i+=9; k+=1
        elif t in(7,8,16,19,20): cp[k]=(t,u2(b,i+1)); i+=3
        elif t in(9,10,11,12,17,18): cp[k]=(t,u2(b,i+1),u2(b,i+3)); i+=5
        elif t==15: cp[k]=(t,b[i+1],u2(b,i+2)); i+=4
        else: raise ValueError('cp %d'%t)
        k+=1
    def s(x): return cp[x][1].decode('utf-8','replace')
    def cn(x): return s(cp[x][1]) if x else None
    c.acc=u2(b,i); c.name=cn(u2(b,i+2)); c.sup=cn(u2(b,i+4)); m=u2(b,i+6); i+=8
    c.ifs=[cn(u2(b,i+2*j)) for j in range(m)]; i+=2*m
    c.crefs=set(); c.mrefs=set(); c.frefs=set(); c.strs=[]; c.indy=set()
    for e in cp:
        if not e: continue
        if e[0]==7:
            x=s(e[1])
            if x[0]=='[':
                x=x.lstrip('['); x=x[1:-1] if x[0]=='L' else None
            if x: c.crefs.add(x)
        elif e[0] in(9,10,11):
            nt=cp[e[2]]; r=(cn(e[1]),s(nt[1]),s(nt[2])); (c.frefs if e[0]==9 else c.mrefs).add(r)
        elif e[0]==8: c.strs.append(s(e[1]))
        elif e[0]==16 or e[0]==12:
            pass
    # clases que salen en descriptores (tipos de NameAndType y MethodType)
    import re
    for e in cp:
        if e and e[0] in(12,16):
            d=s(e[2]) if e[0]==12 else s(e[1])
            for x in re.findall(r'L([^;<>]+);',d): c.crefs.add(x)
    def elem(i):
        t=chr(b[i]); i+=1
        if t in 'BCDFIJSZs':
            e=cp[u2(b,i)]; v=e[1].decode('utf-8','replace') if t=='s' else int.from_bytes(e[1],'big') if e[0]!=1 else None; return v,i+2
        if t=='e': return s(u2(b,i+2)),i+4
        if t=='c': return ('class',s(u2(b,i))),i+2
        if t=='@': return ann(i)
        if t=='[':
            n=u2(b,i); i+=2; r=[]
            for _ in range(n): v,i=elem(i); r.append(v)
            return r,i
        raise ValueError(t)
    def ann(i):
        t=s(u2(b,i)); n=u2(b,i+2); i+=4; d={}
        for _ in range(n):
            k=s(u2(b,i)); v,i=elem(i+2); d[k]=v
        return (t,d),i
    def attrs(i,keep):
        n=u2(b,i); i+=2; out=[]
        for _ in range(n):
            a=s(u2(b,i)); l=u4(b,i+2); i+=6
            if a in('RuntimeInvisibleAnnotations','RuntimeVisibleAnnotations') and keep:
                m=u2(b,i); j=i+2
                for _ in range(m): x,j=ann(j); out.append(x)
            i+=l
        return out,i
    def members(i):
        n=u2(b,i); i+=2; r=[]
        for _ in range(n):
            acc,nm,ds=u2(b,i),s(u2(b,i+2)),s(u2(b,i+4)); an,i=attrs(i+6,True); r.append((acc,nm,ds,an))
        return r,i
    c.fields,i=members(i); c.methods,i=members(i); c.anns,i=attrs(i,True)
    for f in c.fields+c.methods:
        for x in re.findall(r'L([^;<>]+);',f[2]): c.crefs.add(x)
    c.mix=None
    for t,d in c.anns:
        if t==MIXPK+'Mixin;':
            tg=[x[1][1:-1] for x in d.get('value',[]) if isinstance(x,tuple)]+[x.replace('.','/') for x in d.get('targets',[]) if isinstance(x,str)]
            c.mix=tg
    return c
